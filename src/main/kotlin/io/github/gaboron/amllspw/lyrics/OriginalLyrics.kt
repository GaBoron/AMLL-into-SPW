// SPDX-License-Identifier: AGPL-3.0-only
// Port of AMLL core/utils/optimize-lyric.ts (4d8e027), SteveXMH and AMLL contributors.
package io.github.gaboron.amllspw.lyrics

import kotlin.math.roundToLong

private val spaces = Regex("(?U)\\s+")

private fun LyricLine.normalized(): LyricLine {
    // Authored annotation ranges use UTF-16 offsets. Map them through whitespace folding.
    val offsets = if (annotations.isEmpty()) null else IntArray(text.length + 1)
    var before = 0
    var after = 0
    val normalized = words.map { word ->
        val folded = spaces.replace(word.text, " ")
        if (offsets != null) {
            var wasSpace = false
            for (ch in word.text) {
                if (!ch.isWhitespace() || !wasSpace) after++
                wasSpace = ch.isWhitespace()
                offsets[++before] = after
            }
        }
        if (words.size == 1 && word.startMs == 0L && word.endMs == 0L)
            word.copy(text = folded, startMs = startMs, endMs = endMs)
        else word.copy(text = folded)
    }
    val mapped = if (offsets == null) annotations else annotations.mapNotNull {
        if (it.start !in offsets.indices || it.end !in offsets.indices) null
        else it.copy(start = offsets[it.start], end = offsets[it.end]).takeIf { a -> a.end > a.start }
    }
    return copy(words = normalized, annotations = mapped,
        startMs = normalized.firstOrNull()?.startMs ?: startMs,
        endMs = normalized.lastOrNull()?.endMs ?: endMs)
}

private class VocalGroup(val lead: LyricLine, val backing: LyricLine?) {
    private val voices = listOfNotNull(lead, backing)
    private val sung = voices.flatMap { it.words }.filter { it.text.isNotBlank() }
    val start = if (backing == null) lead.startMs else minOf(lead.startMs, backing.startMs,
        sung.minOfOrNull { it.startMs } ?: lead.startMs)
    var end = if (backing == null) lead.endMs else maxOf(lead.endMs, backing.endMs,
        sung.maxOfOrNull { it.endMs } ?: lead.endMs)
}

/** Advance group activation only. Syllables and the source used by SPW stay on their authored clock. */
internal fun LyricDocument.originalLyrics(): LyricDocument {
    val groups = buildList {
        var i = 0
        while (i < lines.size) {
            val lead = lines[i++].normalized()
            val backing = if (!lead.background && lines.getOrNull(i)?.background == true)
                lines[i++].normalized() else null
            add(VocalGroup(lead.copy(background = false), backing))
        }
    }.sortedBy { it.start }
    for ((i, group) in groups.withIndex()) {
        for (j in i + 1 until groups.size) {
            val next = groups[j]
            val overlap = group.end - next.start
            if (overlap <= 0) break
            if (overlap < 500 && (overlap <= 100 || overlap <= (next.end - next.start) * .1)) {
                group.end = next.start
                break
            }
        }
    }
    var previousStart = 0L
    var previousEnd = 0L
    var clusterEnd = 0L
    val optimized = buildList {
        for ((index, group) in groups.withIndex()) {
            val overlap = previousEnd - group.start
            val early = when {
                overlap <= 0 -> maxOf(clusterEnd, group.start - 600)
                overlap < 400 -> maxOf(previousStart, group.start - (overlap * .7).roundToLong())
                else -> maxOf(previousStart, group.start - 400)
            }
            val start = minOf(group.start, early).coerceAtLeast(0)
            add(group.lead.copy(startMs = start, endMs = group.end, group = index))
            group.backing?.let { add(it.copy(startMs = start, endMs = group.end, group = index)) }
            previousStart = start
            previousEnd = group.end
            clusterEnd = maxOf(clusterEnd, group.end)
        }
    }
    return copy(lines = optimized)
}
