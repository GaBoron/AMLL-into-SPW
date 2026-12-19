package io.github.gaboron.amllspw.timeline

internal class CubicBezier(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    fun transform(progress: Float) = NativeTime.bezier(x1, y1, x2, y2, progress)
}
