package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.nativebridge.NativeCabinet

internal class PlaybackRateEstimator {
    private val id = NativeCabinet.receipt(43, 8).getLong()
    init { NativeCabinet.reclaimWhenCollected(this, 47, id) }

    var rate = 1.0; private set

    fun useRate(value: Double) {
        rate = NativeCabinet.receipt(44, 8) { long(id); double(value) }.getDouble()
    }

    fun reset(positionMs: Long, nanos: Long, clearRate: Boolean = false) {
        rate = NativeCabinet.receipt(45, 8) { long(id); long(positionMs); long(nanos); bool(clearRate) }.getDouble()
    }

    fun observe(positionMs: Long, nanos: Long): Boolean {
        val reply = NativeCabinet.receipt(46, 9) { long(id); long(positionMs); long(nanos) }
        rate = reply.getDouble()
        return reply.get().toInt() != 0
    }
}
