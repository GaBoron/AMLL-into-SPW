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
    val profile: CoverBackdropProfile,
)

/** Match the player's square center crop for both the original and synthesized pixels. */
internal fun coverCrop(width: Int, height: Int): Rect {
    val edge = minOf(width, height).toFloat()
    return Rect.makeXYWH((width - edge) / 2f, (height - edge) / 2f, edge, edge)
}

internal fun prepareImmersiveCover(artwork: ImageBitmap, checkCancellation: () -> Unit): ImmersiveCover {
    val fullCrop = coverCrop(artwork.width, artwork.height)
    val fullSource = sampleCover(artwork, fullCrop)
    val crop = trimCoverMatte(fullCrop, fullSource)
    val source = if (crop == fullCrop) fullSource else sampleCover(artwork, crop)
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
        val margins = CoverSide.entries.map { sampleCoverMargin(artwork, fullCrop, crop, it) }
        val pixels = adaptiveCoverEdges(source, matte.background, margins, checkCancellation)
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
        ambient, adaptiveEdges, material, surroundings, profile)
}

private fun coverBitmap(width: Int, height: Int, pixels: IntArray): ImageBitmap =
    BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply {
        setRGB(0, 0, width, height, pixels, 0, width)
    }.toComposeImageBitmap()

private fun sampleCoverMargin(artwork: ImageBitmap, fullCrop: Rect, crop: Rect, edge: CoverSide): IntArray? {
    val vertical = edge == CoverSide.LEFT || edge == CoverSide.RIGHT
    val available = when (edge) {
        CoverSide.LEFT -> crop.left
        CoverSide.RIGHT -> artwork.width - crop.right
        CoverSide.TOP -> crop.top
        CoverSide.BOTTOM -> artwork.height - crop.bottom
    }
    val size = if (vertical) crop.width else crop.height
    val depth = minOf(size * 2f / COVER_SAMPLE_SIZE, available)
    if (depth < 1f) return null
    val strip = when (edge) {
        CoverSide.LEFT -> if (crop.left == fullCrop.left)
            Rect.makeXYWH(crop.left - depth, crop.top, depth, crop.height) else return null
        CoverSide.RIGHT -> if (crop.right == fullCrop.right)
            Rect.makeXYWH(crop.right, crop.top, depth, crop.height) else return null
        CoverSide.TOP -> if (crop.top == fullCrop.top)
            Rect.makeXYWH(crop.left, crop.top - depth, crop.width, depth) else return null
        CoverSide.BOTTOM -> if (crop.bottom == fullCrop.bottom)
            Rect.makeXYWH(crop.left, crop.bottom, crop.width, depth) else return null
    }
    return sampleCover(artwork, strip, if (vertical) 1 else COVER_SAMPLE_SIZE, if (vertical) COVER_SAMPLE_SIZE else 1)
}

private fun sampleCover(
    artwork: ImageBitmap,
    crop: Rect,
    width: Int = COVER_SAMPLE_SIZE,
    height: Int = COVER_SAMPLE_SIZE,
): IntArray {
    return Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.clear(0xff090909.toInt())
        Image.makeFromBitmap(artwork.asSkiaBitmap()).use { image ->
            surface.canvas.drawImageRect(image, crop,
                Rect.makeWH(width.toFloat(), height.toFloat()), SamplingMode.LINEAR, null, true)
        }
        Bitmap().use { bitmap ->
            check(bitmap.allocPixels(surface.imageInfo))
            check(surface.readPixels(bitmap, 0, 0))
            IntArray(width * height) { bitmap.getColor(it % width, it / width) }
        }
    }
}
