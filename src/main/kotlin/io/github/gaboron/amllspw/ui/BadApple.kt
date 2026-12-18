package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.skiaCanvas
import io.github.gaboron.amllspw.cover.ImmersiveInk
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.Paint

internal val LocalBadApple = staticCompositionLocalOf { false }

// White inverts the underlying picture. Black cuts holes in the white bubble for its text.
internal val badAppleControls = ImmersiveInk(
    primary = Color.WHITE, secondary = Color.WHITE, rail = Color.WHITE, spectrumRail = Color.WHITE,
    bubble = Color.WHITE, bubbleText = Color.BLACK,
)

private fun threshold(cutoff: Int) = ByteArray(256) { if (it >= cutoff) -1 else 0 }

/** Quantize after scaling, antialiasing and crossfades. Popup windows also need binary coverage. */
@Composable
internal fun Modifier.badAppleOutput(enabled: Boolean = LocalBadApple.current): Modifier {
    if (!enabled) return this
    return binaryLayer(invert = false)
}

/** Resolve faint strokes independently of the art, so both polarities stay readable. */
@Composable
internal fun Modifier.badAppleInk(enabled: Boolean = LocalBadApple.current): Modifier {
    if (!enabled) return this
    return binaryLayer(invert = true)
}

@Composable
private fun Modifier.binaryLayer(invert: Boolean): Modifier {
    val paint = remember(invert) {
        Paint().apply {
            if (invert) {
                // Keep about half of the 33%-opaque inactive lyric stroke.
                ColorFilter.makeTableARGB(threshold(46), null, null, null).use { colorFilter = it }
                blendMode = BlendMode.DIFFERENCE
            } else {
                val binary = threshold(128)
                val luma = ColorMatrix(
                    .2126f, .7152f, .0722f, 0f, 0f,
                    .2126f, .7152f, .0722f, 0f, 0f,
                    .2126f, .7152f, .0722f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                )
                ColorFilter.makeMatrix(luma).use { gray ->
                    ColorFilter.makeTableARGB(binary, binary, binary, binary).use { step ->
                        ColorFilter.makeComposed(step, gray).use { colorFilter = it }
                    }
                }
            }
        }
    }
    DisposableEffect(paint) { onDispose { paint.close() } }
    return drawWithContent {
        val canvas = drawContext.canvas.skiaCanvas
        canvas.saveLayer(0f, 0f, size.width, size.height, paint)
        try {
            drawContent()
        } finally {
            canvas.restore()
        }
    }
}
