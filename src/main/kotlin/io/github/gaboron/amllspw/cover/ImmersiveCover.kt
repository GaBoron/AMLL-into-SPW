package io.github.gaboron.amllspw.cover

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.awt.image.BufferedImage
import kotlin.coroutines.cancellation.CancellationException

internal class ImmersiveCover(
    val original: ImageBitmap,
    val crop: Rect,
    val surround: ImageBitmap,
    val detailMask: ImageBitmap,
    val ambient: ImageBitmap,
    val adaptiveEdges: ImageBitmap?,
    val material: ImageBitmap,
    val surroundings: List<Int>,
    val compactCorners: CoverCorners,
    val profile: CoverBackdropProfile,
    val moving: Boolean = false,
)

internal fun prepareImmersiveCover(artwork: ImageBitmap, moving: Boolean = false,
    checkCancellation: () -> Unit): ImmersiveCover {
    val bounds = Rect.makeWH(artwork.width.toFloat(), artwork.height.toFloat())
    val fullSource = sampleCover(artwork, bounds)
    // Keep the established matte treatment for square covers. Rectangular artwork uses the entire source.
    val crop = if (!moving && artwork.width == artwork.height) trimCoverMatte(bounds, fullSource) else bounds
    val source = if (crop == bounds) fullSource else sampleCover(artwork, crop)
    val initialField = CoverColorField(source)
    val profile = coverBackdropProfile(source)
    checkCancellation()
    val matte = coverEdgeMatte(source, initialField, profile)
    val field = CoverColorField(source, matte.background)
    checkCancellation()
    val surround = field.surroundPixels(checkCancellation)
    val colors = coverBitmap(COVER_SURROUND_SIZE, COVER_SURROUND_SIZE, surround)
    val ambient = coverBitmap(COVER_AMBIENT_PLATE, COVER_AMBIENT_PLATE * COVER_AMBIENT_LEVELS,
        coverAmbientAtlas(source, matte.background, field, checkCancellation))
    val material = coverBitmap(MATERIAL_COLUMNS * MATERIAL_TILE, MATERIAL_ROWS * MATERIAL_TILE, extractCoverMaterial(source))
    val adaptiveEdges = try {
        val pixels = adaptiveCoverEdges(source, matte.background, checkCancellation)
        coverBitmap(COVER_SAMPLE_SIZE, CoverSide.entries.size, pixels)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        // Ambient diffusion can still render without the optional edge-strip measurements.
        null
    }
    checkCancellation()
    val middle = COVER_SURROUND_SIZE / 2
    val near = COVER_SURROUND_SIZE / 4
    val far = COVER_SURROUND_SIZE - 1 - near
    fun surroundColor(x: Int, y: Int) = surround[y * COVER_SURROUND_SIZE + x]
    val surroundings = listOf(surroundColor(middle, near), surroundColor(far, middle),
        surroundColor(middle, far), surroundColor(near, middle))
    return ImmersiveCover(artwork, crop, colors, coverBitmap(COVER_SAMPLE_SIZE, COVER_SAMPLE_SIZE, matte.mask),
        ambient, adaptiveEdges, material, surroundings, field.compactCorners(profile), profile, moving)
}

private fun coverBitmap(width: Int, height: Int, pixels: IntArray): ImageBitmap =
    BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply {
        setRGB(0, 0, width, height, pixels, 0, width)
    }.toComposeImageBitmap()

private fun sampleCover(artwork: ImageBitmap, crop: Rect): IntArray {
    val size = COVER_SAMPLE_SIZE
    // Synthesis uses normalized UVs. The shader restores the source ratio when drawing the cover.
    return Surface.makeRasterN32Premul(size, size).use { surface ->
        surface.canvas.clear(0xff090909.toInt())
        Image.makeFromBitmap(artwork.asSkiaBitmap()).use { image ->
            surface.canvas.drawImageRect(image, crop,
                Rect.makeWH(size.toFloat(), size.toFloat()), SamplingMode.LINEAR, null, true)
        }
        Bitmap().use { bitmap ->
            check(bitmap.allocPixels(surface.imageInfo))
            check(surface.readPixels(bitmap, 0, 0))
            IntArray(size * size) { bitmap.getColor(it % size, it / size) }
        }
    }
}
