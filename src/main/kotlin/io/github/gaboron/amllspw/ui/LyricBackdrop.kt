package io.github.gaboron.amllspw.ui

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.skiaCanvas
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect

/** Blur the current canvas once per active line, then keep only the moving glyphs. */
internal class LyricBackdrop : AutoCloseable {
    private val mask = Paint().apply { blendMode = BlendMode.DST_IN }
    private val opacity = Paint()

    fun draw(scope: DrawScope, row: LineLayout, bounds: Rect, alpha: Float, ink: DrawScope.() -> Unit) {
        val canvas = scope.drawContext.canvas.skiaCanvas
        val sigma = (row.emPx * .24f).coerceIn(3f, 20f)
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
                    scope.translate(top = row.rubyHeight, block = ink)
                } finally { canvas.restore() }
            } finally { canvas.restore() }
        } finally { canvas.restore() }
    }

    override fun close() {
        mask.close()
        opacity.close()
    }
}
