package io.github.gaboron.amllspw.cover

import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ClipMode
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.Surface
import kotlin.math.ceil
import kotlin.math.floor

/** An opaque, pixel-sized copy of the settled background that can outlive a draw or picture recording. */
internal class ImmersiveBackdropPlate private constructor(
    private val image: Image,
    private val motionBounds: Rect?,
) : AutoCloseable {
    private val paint = Paint()

    fun draw(canvas: Canvas, opacity: Float, moving: Boolean, drawMotion: (Rect) -> Unit) {
        paint.setAlphaf(opacity)
        val patch = motionBounds
        if (!moving || patch == null) {
            canvas.drawImage(image, 0f, 0f, paint)
            return
        }
        // The cached border and live patch are disjoint, so a fading cover has the same alpha everywhere.
        val saved = canvas.save()
        try {
            canvas.clipRect(patch, ClipMode.DIFFERENCE)
            canvas.drawImage(image, 0f, 0f, paint)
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
        private const val RASTER_BAND_HEIGHT = 96

        fun supportsSize(width: Int, height: Int): Boolean =
            width > 0 && height > 0 && width.toLong() * height <= MAX_PIXELS

        fun renderOnGpu(context: DirectContext, renderer: ImmersiveCoverRenderer, cover: ImmersiveCover, width: Int,
            height: Int, anchor: Rect, tone: ImmersiveBackdropTone?, mask: ImmersiveToneMask): ImmersiveBackdropPlate {
            val image = Surface.makeRenderTarget(context, true, ImageInfo.makeN32Premul(width, height)).use { surface ->
                renderer.draw(surface.canvas, width.toFloat(), height.toFloat(), anchor, tone, regionBlend = mask)
                surface.makeImageSnapshot()
            }
            return ImmersiveBackdropPlate(image, motionBounds(cover, anchor, width, height))
        }

        fun rasterize(effect: RuntimeEffect, cover: ImmersiveCover, width: Int, height: Int, anchor: Rect,
            tone: ImmersiveBackdropTone?, mask: ImmersiveToneMask, checkCancellation: () -> Unit): ImmersiveBackdropPlate? {
            if (!supportsSize(width, height)) return null
            val image = Surface.makeRasterN32Premul(width, height).use { surface ->
                ImmersiveCoverRenderer(effect, cover).use { renderer ->
                    for (top in 0 until height step RASTER_BAND_HEIGHT) {
                        checkCancellation()
                        val band = Rect.makeLTRB(0f, top.toFloat(), width.toFloat(),
                            minOf(top + RASTER_BAND_HEIGHT, height).toFloat())
                        renderer.draw(surface.canvas, width.toFloat(), height.toFloat(), anchor, tone,
                            regionBlend = mask, drawBounds = band)
                    }
                }
                surface.makeImageSnapshot()
            }
            return ImmersiveBackdropPlate(image, motionBounds(cover, anchor, width, height))
        }

        private fun motionBounds(cover: ImmersiveCover, anchor: Rect, width: Int, height: Int): Rect? {
            if (!cover.moving) return null
            val side = minOf(anchor.width, anchor.height).coerceAtLeast(1f)
            val crop = cover.crop
            val longest = maxOf(crop.width, crop.height)
            // The moving image only contributes inside the fitted cover in the procedural shader.
            val halfWidth = side * (crop.width / longest) / 2f
            val halfHeight = side * (crop.height / longest) / 2f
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
