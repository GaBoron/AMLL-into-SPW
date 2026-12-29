package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect

internal val RenderOptions.frostedControls: Boolean
    get() = frostedFill && stage == PlayerStage.DEFAULT && !badApple

internal val LocalFrostedControls = compositionLocalOf { false }

@Composable
internal fun Modifier.frostedControl(enabled: Boolean): Modifier {
    if (!enabled || !LocalFrostedControls.current) return this
    val fill = remember { FrostedFill() }
    val color = LocalPlayerColor.current
    DisposableEffect(fill) { onDispose { fill.close() } }
    return drawWithContent {
        fill.draw(this, Rect.makeWH(size.width, size.height), 6.dp.toPx(), 1f, color) {
            drawContent()
        }
    }
}

/** Blur the scene once, then retain only the alpha mask of the supplied content. */
internal class FrostedFill : AutoCloseable {
    // DST_ATOP retains the ink as a fallback in isolated layers without a backdrop.
    private val mask = Paint().apply { blendMode = BlendMode.DST_ATOP }
    private val opacity = Paint()
    private var tint = Color.Unspecified

    fun draw(scope: DrawScope, bounds: Rect, sigma: Float, alpha: Float, color: Color,
        ink: () -> Unit) {
        if (tint != color) {
            // Keep 35% of the blurred scene. Pull extreme inks slightly toward
            // gray so white on white and black on black still leave an edge.
            fun channel(value: Float) = .12f + .76f * value
            val glass = Color(channel(color.red), channel(color.green), channel(color.blue), .65f)
            ColorFilter.makeBlend(glass.toArgb(), BlendMode.SRC_ATOP).use { opacity.colorFilter = it }
            tint = color
        }
        val canvas = scope.drawContext.canvas.skiaCanvas
        opacity.setAlphaf(alpha.coerceIn(0f, 1f))
        canvas.save()
        try {
            // Layer bounds alone are a sizing hint, not a clip.
            canvas.clipRect(bounds)
            ImageFilter.makeBlur(sigma, sigma, FilterTileMode.CLAMP).use { filter ->
                canvas.saveLayer(Canvas.SaveLayerRec(bounds = bounds, paint = opacity, backdrop = filter))
            }
            try {
                canvas.saveLayer(bounds, mask)
                try {
                    ink()
                } finally { canvas.restore() }
            } finally { canvas.restore() }
        } finally { canvas.restore() }
    }

    override fun close() {
        mask.close()
        opacity.close()
    }
}
