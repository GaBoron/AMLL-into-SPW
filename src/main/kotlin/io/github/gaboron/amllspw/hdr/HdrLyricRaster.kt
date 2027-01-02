package io.github.gaboron.amllspw.hdr

import com.sun.jna.Pointer
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Pixmap
import org.jetbrains.skia.Surface
import java.nio.ByteOrder
import kotlin.math.pow

/** Only the strip containing live voices is needed. The host retains the complete SDR frame. */
internal class HdrLyricRaster(val width: Int, val height: Int) : AutoCloseable {
    private val ink = Surface.makeRaster(ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL))
    private val light = Surface.makeRaster(ImageInfo(width, height, ColorType.RGBA_F16, ColorAlphaType.PREMUL))
    private val sourcePixmap = Pixmap()
    private val targetPixmap = Pixmap()

    fun draw(top: Int, viewportHeight: Float, level: Float, paintInk: (Canvas) -> Unit,
        whiteInk: Boolean = false, submit: (Pixmap) -> Unit) {
        val canvas = ink.canvas
        canvas.clear(0)
        canvas.save()
        try {
            canvas.translate(0f, -top.toFloat())
            paintInk(canvas)
        } finally {
            canvas.restore()
        }
        check(ink.peekPixels(sourcePixmap) && light.peekPixels(targetPixmap))
        convert(sourcePixmap, targetPixmap, top, viewportHeight, level, whiteInk)
        submit(targetPixmap)
    }

    // Both surfaces are CPU-owned. Borrow their buffers only until the next draw.
    // Most pixels in a line are empty, so avoid evaluating a full-strip shader or
    // doing a color conversion for transparent pixels, shadows and unsung letters.
    private fun convert(source: Pixmap, target: Pixmap, top: Int, viewport: Float, level: Float, whiteInk: Boolean) {
        val rgba = Pointer(source.addr).getByteBuffer(0, source.computeByteSize().toLong()).order(ByteOrder.LITTLE_ENDIAN)
        val fp16 = Pointer(target.addr).getByteBuffer(0, target.computeByteSize().toLong()).order(ByteOrder.LITTLE_ENDIAN)
        val inputStride = source.rowBytes
        val outputStride = target.rowBytes
        val fadeIn = minOf(48f, viewport * .4f)
        val fadeOut = minOf(80f, viewport * .4f)
        val peak = white(level, 1f)
        for (row in 0 until height) {
            val y = top + row + .5f
            val fade = smooth(y / fadeIn) * smooth((viewport - y) / fadeOut)
            val full = if (fade == 1f) peak else white(level, fade)
            var input = row * inputStride
            var output = row * outputStride
            repeat(width) {
                val pixel = rgba.getInt(input)
                val alpha = pixel ushr 24
                val value = when {
                    alpha <= UNSUNG -> 0L
                    pixel == -1 || (whiteInk && alpha == 255) -> full
                    whiteInk -> white(level, coverage[alpha] * fade)
                    else -> {
                        val opacity = coverage[alpha] * fade
                        val gain = level * opacity
                        val base = alpha shl 8
                        val r = linear[base + (pixel and 255)]
                        val g = linear[base + ((pixel ushr 8) and 255)]
                        val b = linear[base + ((pixel ushr 16) and 255)]
                        half(r * gain) or (half(g * gain) shl 16) or (half(b * gain) shl 32) or (half(opacity) shl 48)
                    }
                }
                fp16.putLong(output, value)
                input += 4
                output += 8
            }
        }
    }

    override fun close() {
        sourcePixmap.close()
        targetPixmap.close()
        light.close()
        ink.close()
    }

    companion object {
        private const val UNSUNG = 122 // 48% maximum unsung opacity in the immersive player
        private fun smooth(t: Float) = if (t >= 1f) 1f else t * t * (3f - 2f * t)
        private val coverage = FloatArray(256) { smooth((it - UNSUNG).coerceAtLeast(0) / (255f - UNSUNG)) }

        // Decode unassociated sRGB once for each pair of 8-bit alpha and premultiplied channel.
        private val linear = FloatArray(256 * 256) {
            val c = ((it and 255) / (it ushr 8).coerceAtLeast(1).toFloat()).coerceAtMost(1f)
            if (c <= .04045f) c / 12.92f else ((c + .055f) / 1.055f).pow(2.4f)
        }

        private fun half(value: Float) = java.lang.Float.floatToFloat16(value).toLong() and 0xffffL

        private fun white(level: Float, opacity: Float): Long {
            val channel = half(level * opacity)
            return channel or (channel shl 16) or (channel shl 32) or (half(opacity) shl 48)
        }
    }
}
