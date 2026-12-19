package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.lyrics.LyricDocument

internal data class LyricLoop(val a: Int, val b: Int? = null) {
    fun pick(index: Int, document: LyricDocument): LyricLoop {
        val line = document.lines[index]
        return if (NativeTime.pick(b != null, document.lines[a].startMs, line.startMs, line.endMs))
            copy(b = index) else LyricLoop(index)
    }
}

internal class LyricLoopPlayback(private val loop: LyricLoop, private val document: LyricDocument) {
    private var requested = Long.MIN_VALUE
    fun target(sample: PlaybackClock.Sample, offsetMs: Long, durationMs: Long): Long? {
        val last = loop.b ?: return null
        val result = NativeTime.loopTarget(document.lines[loop.a].startMs, document.lines[last].endMs, offsetMs,
            durationMs, sample.positionMs, sample.playing.code(), requested, sample.seekGeneration)
        if (result < 0) return null
        requested = sample.seekGeneration
        return result
    }
}
