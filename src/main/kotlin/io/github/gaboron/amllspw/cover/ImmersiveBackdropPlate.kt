package io.github.gaboron.amllspw.cover

import androidx.compose.ui.unit.IntSize
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ClipMode
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** An opaque, size-limited copy of the settled background that can outlive a draw or picture recording. */
internal class ImmersiveBackdropPlate private constructor(
    private val image: Image,
    width: Int, height: Int,
    private val motionBounds: Rect?,
) : AutoCloseable {
    private val paint = Paint()

    private val source = Rect.makeWH(image.width.toFloat(), image.height.toFloat())
    private val target = Rect.makeWH(width.toFloat(), height.toFloat())

    private fun drawPlate(canvas: Canvas) {
        if (source == target) canvas.drawImage(image, 0f, 0f, paint)
        else canvas.drawImageRect(image, source, target, SamplingMode.LINEAR, paint, true)
    }

    fun draw(canvas: Canvas, opacity: Float, moving: Boolean, drawMotion: (Rect) -> Unit) {
        paint.setAlphaf(opacity)
        val patch = motionBounds
        if (!moving || patch == null) {
            drawPlate(canvas)
            return
        }
        // The cached border and live patch are disjoint, so a fading cover has the same alpha everywhere.
        val saved = canvas.save()
        try {
            canvas.clipRect(patch, ClipMode.DIFFERENCE)
            drawPlate(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
        drawMotion(patch)
    }

    override fun close() {
        paint.close()
        image.close()
    }

    companion object {
        // Keep a plate at native resolution through 4K, with a bounded allocation on larger surfaces.
        private const val MAX_PIXELS = 3840L * 2160
        private const val MAX_BAND_PIXELS = 32 * 1024

        fun rasterSize(width: Int, height: Int): IntSize {
            if (width <= 0 || height <= 0) return IntSize.Zero
            val scale = minOf(1.0, sqrt(MAX_PIXELS / (width.toDouble() * height)), 8192.0 / maxOf(width, height))
            return IntSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
        }

        fun renderOnGpu(context: DirectContext, renderer: ImmersiveCoverRenderer, cover: ImmersiveCover, width: Int,
            height: Int, anchor: Rect, tone: ImmersiveBackdropTone?, mask: ImmersiveToneMask): ImmersiveBackdropPlate {
            val size = rasterSize(width, height)
            val image = Surface.makeRenderTarget(context, true, ImageInfo.makeN32Premul(size.width, size.height)).use { surface ->
                surface.canvas.scale(size.width.toFloat() / width, size.height.toFloat() / height)
                renderer.draw(surface.canvas, width.toFloat(), height.toFloat(), anchor, tone, regionBlend = mask)
                surface.makeImageSnapshot()
            }
            return ImmersiveBackdropPlate(image, width, height, motionBounds(cover, anchor, width, height))
        }

        fun rasterize(effect: RuntimeEffect, cover: ImmersiveCover, width: Int, height: Int, anchor: Rect,
            tone: ImmersiveBackdropTone?, mask: ImmersiveToneMask, checkCancellation: () -> Unit): ImmersiveBackdropPlate? {
            val size = rasterSize(width, height)
            if (size == IntSize.Zero) return null
            val scaleY = size.height.toFloat() / height
            val image = Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                surface.canvas.scale(size.width.toFloat() / width, scaleY)
                ImmersiveCoverRenderer(effect, cover).use { renderer ->
                    // Limit work between cancellation checks even on ultrawide displays.
                    val bandHeight = (MAX_BAND_PIXELS / size.width).coerceIn(1, 96)
                    for (top in 0 until size.height step bandHeight) {
                        checkCancellation()
                        val band = Rect.makeLTRB(0f, top / scaleY, width.toFloat(),
                            minOf(top + bandHeight, size.height) / scaleY)
                        renderer.draw(surface.canvas, width.toFloat(), height.toFloat(), anchor, tone,
                            regionBlend = mask, drawBounds = band)
                    }
                }
                surface.makeImageSnapshot()
            }
            return ImmersiveBackdropPlate(image, width, height, motionBounds(cover, anchor, width, height))
        }

        private fun motionBounds(cover: ImmersiveCover, anchor: Rect, width: Int, height: Int): Rect? {
            if (!cover.moving) return null
            val fit = immersiveCoverFit(anchor, width.toFloat(), cover.crop)
            val halfWidth = fit.width / 2f
            val halfHeight = fit.height / 2f
            val x = (anchor.left + anchor.right) / 2f
            val y = (anchor.top + anchor.bottom) / 2f
            val left = floor(x - halfWidth).coerceAtLeast(0f)
            val top = floor(y - halfHeight).coerceAtLeast(0f)
            val right = ceil(x + halfWidth).coerceAtMost(width.toFloat())
            val bottom = ceil(y + halfHeight).coerceAtMost(height.toFloat())
            return if (right > left && bottom > top) Rect.makeLTRB(left, top, right, bottom) else null
        }
    }
}
