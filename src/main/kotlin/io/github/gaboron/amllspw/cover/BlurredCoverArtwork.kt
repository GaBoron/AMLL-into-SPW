package io.github.gaboron.amllspw.cover

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RRect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

/** Blur the cover into transparent margins so overlapping layers retain their own contours. */
internal fun blurredCoverArtwork(artwork: ImageBitmap, enhanced: Boolean = false): ImageBitmap {
    val edge = minOf(artwork.width, artwork.height).toFloat()
    val left = (artwork.width - edge) / 2f
    val top = (artwork.height - edge) / 2f
    // The enhanced texture uses the full frame, including the ends of rectangular covers.
    val crop = if (enhanced) Rect.makeWH(artwork.width.toFloat(), artwork.height.toFloat())
        else Rect.makeXYWH(left, top, edge, edge)
    // Preserve the cover-to-padding and blur ratios of a 512px source at a bounded texture size.
    val scale = 256f / (512f + 180f)
    val inset = 90f * scale
    val content = 512f * scale
    val bounds = Rect.makeXYWH(inset, inset, content, content)
    val cornerRadius = content * if (enhanced) .12f else .5f
    val sigma = (if (enhanced) 30f else 40f) * scale
    return Surface.makeRasterN32Premul(256, 256).use { source ->
        source.canvas.clear(0)
        source.canvas.clipRRect(RRect.makeLTRB(bounds.left, bounds.top, bounds.right, bounds.bottom, cornerRadius), true)
        Image.makeFromBitmap(artwork.asSkiaBitmap()).use { image ->
            source.canvas.drawImageRect(image, crop, bounds, SamplingMode.LINEAR, null, true)
        }
        Surface.makeRasterN32Premul(256, 256).use { blurred ->
            blurred.canvas.clear(0)
            // Padding contains the Gaussian tail; the blur must not be clipped to the cover circle.
            ImageFilter.makeBlur(sigma, sigma, FilterTileMode.DECAL).use { blur ->
                Paint().use { paint ->
                    paint.imageFilter = blur
                    source.makeImageSnapshot().use { blurred.canvas.drawImage(it, 0f, 0f, paint) }
                }
            }
            blurred.makeImageSnapshot().use { it.toComposeImageBitmap() }
        }
    }
}

/** Shared by tracks with identical artwork. Only the visible flow mode requests a texture. */
internal class FlowArtwork(private val source: ImageBitmap) {
    private val standard = lazy { blurredCoverArtwork(source) }
    private val enhanced = lazy { blurredCoverArtwork(source, enhanced = true) }
    private fun texture(full: Boolean) = if (full) enhanced else standard
    fun cached(full: Boolean) = texture(full).takeIf { it.isInitialized() }?.value
    fun prepare(full: Boolean) = texture(full).value
}
