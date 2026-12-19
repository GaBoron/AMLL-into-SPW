package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.core.NativeHandle
import io.github.gaboron.amllspw.lyrics.LyricDocument

internal class LyricTimeline(val document: LyricDocument, private val original: Boolean = false) {
    data class Group(val id: Int, val lines: List<Int>, val start: Long, val end: Long)
    data class Frame(val active: Set<Int>, val focus: Int, val interlude: Interlude?,
        val highlightedGroups: Set<Int>? = null)
    data class Interlude(val start: Long, val end: Long, val beforeGroup: Int)

    private val handle: NativeHandle
    val groups: List<Group>
    private val output = LongArray(7 + document.lines.size * 2)
    private var cached: Frame? = null

    init {
        val input = LongArray(document.lines.size * 4)
        document.lines.forEachIndexed { i, line ->
            input[i * 4] = line.group.toLong()
            input[i * 4 + 1] = line.startMs
            input[i * 4 + 2] = line.endMs
            input[i * 4 + 3] = if (line.background) 1 else 0
        }
        val layout = LongArray(1 + document.lines.size * 5)
        handle = NativeHandle(NativeTime.timeline(input, original, layout), NativeTime::dropTimeline)
        var cursor = 1
        groups = List(layout[0].toInt()) {
            val id = layout[cursor++].toInt()
            val start = layout[cursor++]
            val end = layout[cursor++]
            Group(id, List(layout[cursor++].toInt()) { layout[cursor++].toInt() }, start, end)
        }
    }

    fun frame(ms: Long): Frame {
        cached?.let { if (ms >= output[0] && ms < output[1]) return it }
        val size = handle.access { NativeTime.frame(it, ms, output) }
        val interlude = if (output[5] < 0) null else Interlude(output[3], output[4], output[5].toInt())
        val split = 7 + output[6].toInt()
        fun indices(start: Int, end: Int) = (start until end).mapTo(linkedSetOf()) { output[it].toInt() }
        return Frame(indices(7, split), output[2].toInt(), interlude,
            if (original) indices(split, size) else null).also { cached = it }
    }
}
