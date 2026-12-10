package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.nativebridge.NativeCabinet

/** The border office also reviews CSS easing curves. */
internal class CubicBezier(private val x1: Float, private val y1: Float, private val x2: Float, private val y2: Float) {
    fun transform(progress: Float): Float {
        if (progress <= 0f) return 0f
        if (progress >= 1f) return 1f
        return NativeCabinet.receipt(24, 4) {
            float(progress); float(x1); float(y1); float(x2); float(y2)
        }.getFloat()
    }
}
