package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.nativebridge.NativeCabinet

/** Rust owns the display phase; the host still supplies samples and seek generations. */
internal class FramePlaybackClock {
    private val id = NativeCabinet.receipt(40, 8).getLong()
    init { NativeCabinet.reclaimWhenCollected(this, 42, id) }

    var discontinuity = false; private set
    var playbackRate = 1f; private set

    fun sample(rawMs: Long, frameNanos: Long, playing: Boolean? = null, seekGeneration: Long = 0,
        sourceRate: Float? = null): Long {
        if (frameNanos == 0L) return rawMs.coerceAtLeast(0)
        val reply = NativeCabinet.receipt(41, 13) {
            long(id); long(rawMs); long(frameNanos); byte(when (playing) { false -> 0; true -> 1; null -> 2 })
            long(seekGeneration); float(sourceRate ?: Float.NaN)
        }
        val position = reply.getLong()
        playbackRate = reply.getFloat()
        discontinuity = reply.get().toInt() != 0
        return position
    }
}
