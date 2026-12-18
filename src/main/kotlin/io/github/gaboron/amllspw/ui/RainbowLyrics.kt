package io.github.gaboron.amllspw.ui

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.skiaCanvas
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Color4f
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Gradient
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Shader

/** Reuse the same repeating gradient across rows. Only its transform moves each frame. */
internal class RainbowLyrics : AutoCloseable {
    private val light = gradient(0xff7586, 0xffb76b, 0xffed80, 0x7bf4a8, 0x62eaff, 0x84acff, 0xc89aff, 0xff87dc)
    private val dark = gradient(0x981732, 0x904100, 0x755900, 0x00613b, 0x005e73, 0x183e9e, 0x61259c, 0x91156f)
    private var phase = 0f

    fun advance(dt: Float) {
        phase = (phase + dt / 6f) % 1f
    }

    fun paintRow(scope: DrawScope, row: LineLayout, height: Float, darkInk: Boolean, content: () -> Unit) {
        val canvas = scope.drawContext.canvas.skiaCanvas
        val padding = maxOf(row.emPx * 1.5f, MAX_LYRIC_BLUR_RADIUS * 3f)
        val width = row.main.size.width.toFloat()
        val period = minOf(width, row.emPx * 8f).coerceAtLeast(1f)
        // Stagger neighbouring voices by one hue, independent of scrolling, wrapping and focus.
        val offset = phase - (row.documentIndex % 8) / 8f
        canvas.saveLayer(-padding, -padding, width + padding, height + padding, null)
        try {
            content()
            canvas.translate(period * offset, 0f)
            canvas.scale(period, period)
            canvas.drawPaint(if (darkInk) dark else light)
        } finally {
            canvas.restore()
        }
    }

    private fun gradient(vararg rgb: Int): Paint {
        val stops = Array(rgb.size + 1) { Color4f(rgb[it % rgb.size] or 0xff000000.toInt()) }
        val gradient = Gradient(Gradient.Colors(stops, tileMode = FilterTileMode.REPEAT))
        // A small diagonal gives wrapped lines different hues. This vector projects a
        // horizontal shift of exactly one unit onto one complete cycle of the gradient.
        val slope = .2f
        val x = 1f / (1f + slope * slope)
        return Shader.makeLinearGradient(0f, 0f, x, x * slope, gradient).use { shader ->
            Paint().also {
                it.shader = shader
                // Tint white ink and glow without changing alpha or whitening black shadows.
                it.blendMode = BlendMode.MODULATE
            }
        }
    }

    override fun close() {
        light.close()
        dark.close()
    }
}
