package io.github.gaboron.amllspw.cover

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import kotlin.math.roundToInt

internal data class ImmersiveRevealTextures(val artwork: ImageBitmap, val material: ImageBitmap)

/** Flatten the procedural cover shaders on a background CPU raster before starting a GPU transition. */
internal fun rasterizeImmersiveReveal(
    outgoing: ImmersiveCover?,
    incoming: ImmersiveCover?,
    width: Float,
    height: Float,
    anchor: Rect,
    outgoingTone: ImmersiveBackdropTone?,
    incomingTone: ImmersiveBackdropTone?,
    checkCancellation: () -> Unit,
): Pair<ImmersiveRevealTextures?, ImmersiveRevealTextures?> {
    require(width > 0f && height > 0f)
    val scale = minOf(1f, 960f / maxOf(width, height))
    val columns = (width * scale).roundToInt().coerceAtLeast(1)
    val rows = (height * scale).roundToInt().coerceAtLeast(1)
    return ImmersiveCoverRenderer.makeEffect().use { effect ->
        fun flatten(cover: ImmersiveCover?, tone: ImmersiveBackdropTone?): ImmersiveRevealTextures? {
            if (cover == null) return null
            return ImmersiveCoverRenderer(effect, cover).use { renderer ->
                fun frame(materialOnly: Boolean): ImageBitmap {
                    checkCancellation()
                    return Surface.makeRasterN32Premul(columns, rows).use { surface ->
                        surface.canvas.scale(columns / width, rows / height)
                        renderer.draw(surface.canvas, width, height, anchor, tone, materialOnly)
                        surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
                    }
                }
                ImmersiveRevealTextures(frame(false), frame(true))
            }
        }
        flatten(outgoing, outgoingTone) to flatten(incoming, incomingTone)
    }
}

internal fun immersiveRevealTextureShader(bitmap: ImageBitmap, width: Float, height: Float): Shader =
    Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
        val matrix = Matrix33(width / image.width, 0f, 0f, 0f, height / image.height, 0f, 0f, 0f, 1f)
        image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, matrix)
    }
