package io.github.gaboron.amllspw.cover

import androidx.compose.ui.geometry.Rect
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Rect as SkiaRect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** A bounded raster from the same shader that paints the visible artwork. Regions are in page pixels. */
internal class ImmersiveBackdropSamples private constructor(
    private val pixels: IntArray,
    private val columns: Int,
    private val rows: Int,
    private val width: Float,
    private val height: Float,
) {
    fun colors(region: Rect, incoming: ImmersiveBackdropSamples? = null, mask: ImmersiveRevealMask? = null): IntArray {
        val left = floor(region.left / width * columns).toInt().coerceIn(0, columns - 1)
        val top = floor(region.top / height * rows).toInt().coerceIn(0, rows - 1)
        val right = ceil(region.right / width * columns).toInt().coerceIn(left + 1, columns)
        val bottom = ceil(region.bottom / height * rows).toInt().coerceIn(top + 1, rows)
        val stride = right - left
        return IntArray(stride * (bottom - top)) { index ->
            val column = left + index % stride
            val row = top + index / stride
            val sample = row * columns + column
            val outgoing = pixels[sample]
            if (incoming == null || mask == null) outgoing else {
                val weight = mask.at((column + .5f) * width / columns, (row + .5f) * height / rows)
                when {
                    weight <= 0f -> outgoing
                    weight >= 1f -> incoming.pixels[sample]
                    else -> {
                        val target = incoming.pixels[sample]
                        fun channel(shift: Int, previous: Int = outgoing ushr shift and 255): Int =
                            (previous + ((target ushr shift and 255) - previous) * weight).roundToInt() shl shift
                        0xff000000.toInt() or channel(16) or channel(8) or channel(0)
                    }
                }
            }
        }
    }

    companion object {
        fun render(effect: RuntimeEffect, cover: ImmersiveCover, width: Float, height: Float, anchor: Rect,
            tone: ImmersiveBackdropTone? = null): ImmersiveBackdropSamples {
            val extent = maxOf(width, height)
            val columns = (72 * width / extent).roundToInt().coerceAtLeast(24)
            val rows = (72 * height / extent).roundToInt().coerceAtLeast(24)
            return Surface.makeRasterN32Premul(columns, rows).use { surface ->
                surface.canvas.scale(columns / width, rows / height)
                ImmersiveCoverRenderer(effect, cover).use {
                    it.draw(surface.canvas, width, height, SkiaRect.makeLTRB(anchor.left, anchor.top, anchor.right, anchor.bottom), tone)
                }
                Bitmap().use { bitmap ->
                    check(bitmap.allocPixels(surface.imageInfo) && surface.readPixels(bitmap, 0, 0))
                    val pixels = IntArray(columns * rows) { bitmap.getColor(it % columns, it / columns) }
                    ImmersiveBackdropSamples(pixels, columns, rows, width, height)
                }
            }
        }
    }
}
