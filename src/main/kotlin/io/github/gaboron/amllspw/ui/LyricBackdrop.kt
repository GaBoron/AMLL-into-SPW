package io.github.gaboron.amllspw.ui

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.skiaCanvas
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect

/** Blur the current canvas once per active line, then keep only the moving glyphs. */
internal class LyricBackdrop : AutoCloseable {
    // DST_ATOP retains the ink as a fallback in isolated layers without a backdrop.
    private val mask = Paint().apply { blendMode = BlendMode.DST_ATOP }
    private val opacity = Paint().apply {
        // Fit to the reference bar: lift dark areas, lower highlights, and add
        // the same offset to RGB so local color differences survive the blur.
        val lift = 57f / 255f
        val tone = ColorMatrix(
            .903f, -.150f, -.062f, 0f, lift,
            -.097f, .850f, -.062f, 0f, lift,
            -.097f, -.150f, .938f, 0f, lift,
            0f, 0f, 0f, 1f, 0f,
        )
        ColorFilter.makeMatrix(tone).use { colorFilter = it }
    }

    fun draw(scope: DrawScope, row: LineLayout, bounds: Rect, alpha: Float, ink: DrawScope.() -> Unit) {
        val canvas = scope.drawContext.canvas.skiaCanvas
        val sigma = (row.emPx * .21f).coerceIn(3f, 32f)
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
