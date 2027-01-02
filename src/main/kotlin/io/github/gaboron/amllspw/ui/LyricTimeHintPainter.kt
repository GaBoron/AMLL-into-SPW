package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RRect

/** Draw after the lyric fade so only the pixels behind the timestamp are blurred. */
internal class LyricTimeHintPainter(private val measurer: TextMeasurer) : AutoCloseable {
    private var lastPosition = -1L
    private lateinit var label: TextLayoutResult
    private var blurSigma = Float.NaN
    private var blurFilter: ImageFilter? = null

    private fun blur(sigma: Float): ImageFilter {
        if (blurSigma == sigma) blurFilter?.let { return it }
        blurFilter?.close()
        return ImageFilter.makeBlur(sigma, sigma, FilterTileMode.CLAMP).also {
            blurFilter = it
            blurSigma = sigma
        }
    }

    fun DrawScope.paint(point: Offset, positionMs: Long, lyricColor: Color) {
        if (lastPosition != positionMs) {
            label = measurer.measure(playerTime(positionMs), PlayerBubbleStyle.text, maxLines = 1)
            lastPosition = positionMs
        }
        val width = label.size.width + PlayerBubbleStyle.padding.toPx() * 2
        val height = PlayerBubbleStyle.height.toPx()
        if (width > size.width || height > size.height) return
        val gap = 12.dp.toPx()
        val x = if (point.x + gap + width <= size.width) point.x + gap else point.x - gap - width
        val y = if (point.y >= gap + height) point.y - gap - height else point.y + gap
        val origin = Offset(x.coerceIn(0f, size.width - width), y.coerceIn(0f, size.height - height))
        val radius = PlayerBubbleStyle.radius.toPx()
        val bounds = RRect.makeXYWH(origin.x, origin.y, width, height, radius)
        val canvas = drawContext.canvas.skiaCanvas
        val sigma = 9.dp.toPx()
        canvas.save()
        try {
            canvas.clipRRect(bounds, true)
            canvas.saveLayer(Canvas.SaveLayerRec(bounds = bounds, backdrop = blur(sigma)))
            canvas.restore()
        } finally {
            canvas.restore()
        }
        val light = lyricColor.luminance() > .35f
        val ink = if (light) Color.White else Color.Black
        val contrast = if (light) Color.Black else Color.White
        drawRoundRect(ink.copy(alpha = .16f), origin, Size(width, height), CornerRadius(radius),
            style = Stroke(1.dp.toPx()))
        drawText(label, ink, origin + Offset(PlayerBubbleStyle.padding.toPx(), (height - label.size.height) / 2),
            shadow = Shadow(contrast.copy(alpha = .45f), blurRadius = 3.dp.toPx()))
    }

    override fun close() {
        blurFilter?.close()
        blurFilter = null
        blurSigma = Float.NaN
    }
}
