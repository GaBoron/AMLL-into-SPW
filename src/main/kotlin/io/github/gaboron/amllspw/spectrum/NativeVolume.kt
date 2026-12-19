package io.github.gaboron.amllspw.spectrum

import io.github.gaboron.amllspw.core.NativeCore

/** Optional deterministic level source. Production sessions draw levels in the engine. */
internal fun interface VolumeDraw {
    fun draw(previous: Int): Int
}

internal object NativeVolume {
    init { NativeCore.load() }

    // poll returns a nonnegative seek position, a negative wait duration or a device command.
    const val READ = Long.MIN_VALUE
    const val DISCARD = Long.MIN_VALUE + 1

    external fun create(): Long
    external fun release(id: Long)
    external fun tick(
        id: Long, position: Long, generation: Long, playing: Boolean, stored: Float,
        scanning: Boolean, source: VolumeDraw?, route: FloatArray,
    ): Boolean
    external fun calibrate(
        id: Long, position: Long, generation: Long, period: Double, first: Double, estimated: Boolean,
    )
    external fun attach(id: Long, rate: Int, channels: Int): Int
    external fun poll(
        id: Long, position: Long, generation: Long, playing: Boolean, stored: Float,
        queued: Int, ready: Boolean, now: Long, route: FloatArray,
    ): Long
    external fun render(
        id: Long, position: Long, generation: Long, playing: Boolean, stored: Float,
        samples: FloatArray, count: Int, pcm: ByteArray, now: Long, source: VolumeDraw?, route: FloatArray,
    ): Boolean
    external fun detach(id: Long, stored: Float, closing: Boolean, route: FloatArray)
}
