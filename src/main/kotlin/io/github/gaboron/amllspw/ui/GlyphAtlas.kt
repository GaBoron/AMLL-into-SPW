package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.TextLayoutResult
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import kotlin.math.ceil

/** Bounded white text masks: shape/rasterize a line once, then move sampled pixels each frame. */
internal class GlyphAtlas(private val capacity: Int = 8) : AutoCloseable {
    class Entry(val text: TextLayoutResult, val image: Image, val padding: Float, private val emPx: Float) : AutoCloseable {
        private var frosted: Image? = null

        fun fill(enabled: Boolean): Image {
            if (!enabled) return image
            return frosted ?: frost().also { frosted = it }
        }

        // Center the Gaussian on the ink to avoid directional highlights. The
        // translucent base keeps thin strokes legible, even in sparse glyphs.
        private fun frost(): Image = Surface.makeRasterN32Premul(image.width, image.height).use { surface ->
            val canvas = surface.canvas
            val sigma = (emPx * RESOLUTION * .085f).coerceAtLeast(1f)
            canvas.clear(0x74ffffff)
            Paint().use { paint ->
                ImageFilter.makeBlur(sigma, sigma, FilterTileMode.DECAL).use { paint.imageFilter = it }
                paint.alpha = 162
                canvas.drawImage(image, 0f, 0f, paint)
                // Clip only the fill. The optional outer glow uses the original mask.
                paint.imageFilter = null
                paint.alpha = 255
                paint.blendMode = BlendMode.DST_IN
                canvas.drawImage(image, 0f, 0f, paint)
            }
            surface.makeImageSnapshot()
        }

        override fun close() {
            frosted?.close()
            image.close()
        }
    }
    private val entries = ArrayDeque<Entry>()

    fun get(layout: LineLayout, scope: DrawScope): Entry = get(layout.main, layout.emPx, scope)

    fun get(text: TextLayoutResult, emPx: Float, scope: DrawScope): Entry {
        entries.firstOrNull { it.text === text }?.let { entries.remove(it); entries.addLast(it); return it }
        val padding = ceil(emPx * .25f)
        val width = ceil((text.size.width + padding * 2) * RESOLUTION).toInt().coerceAtLeast(1)
        val height = ceil((text.size.height + padding * 2) * RESOLUTION).toInt().coerceAtLeast(1)
        val image = Surface.makeRasterN32Premul(width, height).use { surface ->
            surface.canvas.scale(RESOLUTION, RESOLUTION)
            surface.canvas.translate(padding, padding)
            CanvasDrawScope().draw(scope, text.layoutInput.layoutDirection, surface.canvas.asComposeCanvas(),
                Size(text.size.width.toFloat(), text.size.height.toFloat())) {
                drawText(text, color = Color.White)
            }
            surface.makeImageSnapshot()
        }
        return Entry(text, image, padding, emPx).also {
            entries.addLast(it)
            while (entries.size > capacity) entries.removeFirst().close()
        }
    }
    fun clear() { entries.forEach { it.close() }; entries.clear() }
    override fun close() = clear()
    companion object { const val RESOLUTION = 2f }
}
