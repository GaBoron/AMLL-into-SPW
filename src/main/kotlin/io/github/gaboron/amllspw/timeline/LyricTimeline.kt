package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.nativebridge.NativeCabinet

/** JVM ticket for a playlist of intervals stored in the Rust cabinet. */
internal class LyricTimeline(val document: LyricDocument) {
    data class Group(val id: Int, val lines: List<Int>, val start: Long, val end: Long)
    data class Frame(val active: Set<Int>, val focus: Int, val interlude: Interlude?)
    data class Interlude(val start: Long, val end: Long, val beforeGroup: Int)

    private val id: Long
    val groups: List<Group>

    init {
        val registration = NativeCabinet.receipt(10, 12 + document.lines.size * 28) {
            int(document.lines.size)
            for (line in document.lines) {
                int(line.group); long(line.startMs); long(line.endMs); bool(line.background)
            }
        }
        id = registration.getLong()
        groups = List(registration.getInt()) {
            val group = registration.getInt()
            val start = registration.getLong()
            val end = registration.getLong()
            Group(group, List(registration.getInt()) { registration.getInt() }, start, end)
        }
        NativeCabinet.reclaimWhenCollected(this, 12, id)
    }

    fun frame(ms: Long): Frame {
        val reply = NativeCabinet.receipt(11, 29 + document.lines.size * 4) { long(id); long(ms) }
        val focus = reply.getInt()
        val active = LinkedHashSet<Int>()
        repeat(reply.getInt()) { active.add(reply.getInt()) }
        val gap = if (reply.get().toInt() != 0) Interlude(reply.getLong(), reply.getLong(), reply.getInt()) else null
        return Frame(active, focus, gap)
    }
}
