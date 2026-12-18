package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.lyrics.LyricDocument

/** A group can contain several independently active voices; focus never determines activation. */
internal class LyricTimeline(val document: LyricDocument, private val original: Boolean = false) {
    data class Group(val id: Int, val lines: List<Int>, val start: Long, val end: Long)
    data class Frame(val active: Set<Int>, val focus: Int, val interlude: Interlude?,
        val highlightedGroups: Set<Int>? = null)
    data class Interlude(val start: Long, val end: Long, val beforeGroup: Int)

    val groups = document.lines.indices.groupBy { document.lines[it].group }.map { (id, indices) ->
        Group(id, indices, indices.minOf { document.lines[it].startMs }, indices.maxOf { document.lines[it].endMs })
    }.sortedBy { it.start }

    private var cached: Frame? = null
    private var validFrom = 0L
    private var validUntil = 0L

    fun frame(ms: Long): Frame {
        cached?.let { if (ms >= validFrom && ms < validUntil) return it }
        // Focus, active voices and interlude membership change only at line boundaries.
        validFrom = Long.MIN_VALUE
        validUntil = Long.MAX_VALUE
        fun boundary(time: Long) {
            if (time <= ms) validFrom = maxOf(validFrom, time) else validUntil = minOf(validUntil, time)
        }
        for (line in document.lines) {
            boundary(line.startMs)
            boundary(line.endMs)
        }
        val active = document.lines.indices.filterTo(linkedSetOf()) { document.lines[it].active(ms) }
        val first = groups.indexOfFirst { group -> group.lines.any { it in active } }
        val primary = groups.indexOfFirst { group -> group.lines.any { it in active && !document.lines[it].background } }
        val past = groups.indexOfLast { it.start <= ms }
        val next = groups.indexOfFirst { it.start > ms }
        val previousEnd = groups.filter { it.start <= ms }.maxOfOrNull { it.end } ?: 0L
        val interlude = if (active.isEmpty() && next >= 0 && groups[next].start - previousEnd >= 7_000)
            Interlude(previousEnd, groups[next].start, next) else null
        if (original) {
            // AMLL base/timeline.ts (4d8e027). Reconstruct from the last onset even after a backward seek.
            // Singing stops on the authored clock, but light and focus persist until the next onset.
            val anchor = groups.indexOfLast { it.start <= ms && it.end > it.start }
            val held = linkedSetOf<Int>()
            if (anchor >= 0) {
                for (index in 0..anchor) if (groups[index].end > groups[anchor].start) held.add(index)
            }
            val focus = held.firstOrNull() ?: 0
            if (active.isEmpty() && (interlude != null || next < 0)) held.clear()
            return Frame(active, focus, interlude, held).also { cached = it }
        }
        // A sustained backing voice must keep singing without pinning the scroll focus to
        // its old paragraph. Between lead lines, hold the latest paragraph rather than
        // returning to the backing voice on every short gap.
        val focus = when {
            primary >= 0 -> primary
            first >= 0 -> maxOf(first, past)
            interlude != null -> next
            else -> past
        }
        return Frame(active, focus.coerceAtLeast(0), interlude).also { cached = it }
    }
}
