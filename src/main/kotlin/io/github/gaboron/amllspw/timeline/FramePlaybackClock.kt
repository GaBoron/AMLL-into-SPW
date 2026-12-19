package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.core.NativeHandle

internal class FramePlaybackClock {
    private val handle = NativeHandle(NativeTime.createDisplay(), NativeTime::dropDisplay)
    private val result = longArrayOf(0, 0, 1f.toBits().toLong())
    val discontinuity get() = result[1] != 0L
    val playbackRate get() = Float.fromBits(result[2].toInt())

    fun sample(rawMs: Long, frameNanos: Long, playing: Boolean? = null, seekGeneration: Long = 0,
        sourceRate: Float? = null): Long {
        if (frameNanos == 0L) return rawMs.coerceAtLeast(0)
        handle.access { NativeTime.display(it, rawMs, frameNanos, playing.code(), seekGeneration, sourceRate ?: 0f, result) }
        return result[0]
    }
}
