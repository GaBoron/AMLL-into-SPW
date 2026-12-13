package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.lyrics.LyricDocument

/** Document indices distinguish simultaneous voices even when they share timestamps. */
internal data class LyricLoop(val a: Int, val b: Int? = null) {
    fun pick(index: Int, document: LyricDocument): LyricLoop {
        val first = document.lines[a]
        val last = document.lines[index]
        return if (b == null && last.startMs >= first.startMs && last.endMs > first.startMs)
            copy(b = index)
        else LyricLoop(index)
    }
}

/** One return per playback trajectory, including when the host takes several ticks to confirm. */
internal class LyricLoopPlayback(private val loop: LyricLoop, private val document: LyricDocument) {
    private var requestedGeneration: Long? = null

    fun target(sample: PlaybackClock.Sample, offsetMs: Long, durationMs: Long): Long? {
        val b = loop.b ?: return null
        if (sample.playing != true || requestedGeneration == sample.seekGeneration) return null
        val start = (document.lines[loop.a].startMs + offsetMs).coerceAtLeast(0)
        val end = (document.lines[b].endMs + offsetMs).coerceAtMost(durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        if (end <= start || sample.positionMs < end) return null
        requestedGeneration = sample.seekGeneration
        return start
    }
}
