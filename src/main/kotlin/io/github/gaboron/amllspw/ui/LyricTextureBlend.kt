package io.github.gaboron.amllspw.ui

import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Rect as SkiaRect

/** Interpolate premultiplied colors without constructing per-frame shader graphs. */
internal class LyricTextureBlend : AutoCloseable {
    private val paint = Paint()

    fun draw(canvas: Canvas, low: Image, high: Image?, bounds: SkiaRect, fraction: Float, opacity: Float,
        additive: Boolean = false) {
        val alpha = opacity.coerceIn(0f, 1f)
        fun sample(image: Image, weight: Float, plus: Boolean) {
            paint.blendMode = if (plus) BlendMode.PLUS else BlendMode.SRC_OVER
            paint.setAlphaf(alpha * weight)
            canvas.drawImageRect(image, lyricBlurImageBounds(image), bounds, SamplingMode.LINEAR, paint, true)
        }
        if (high == null || fraction <= 0f) {
            sample(low, 1f, additive)
            return
        }
        // PLUS needs an isolated destination. During a fallback fade the caller
        // already owns that layer, so both textures can go straight into it.
        if (!additive) canvas.saveLayer(bounds, null)
        try {
            sample(low, 1f - fraction, additive)
            sample(high, fraction, true)
        } finally {
            if (!additive) canvas.restore()
        }
    }

    override fun close() { paint.close() }
}
