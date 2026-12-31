package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

internal const val CARD_WIDTH = 1080

/** Geometry in export pixels. The space between the two margins grows with the lyrics. */
internal enum class ShareTemplate(
    val label: String,
    val top: Int,
    val bottom: Int,
    val pad: Int = 64,
    val centered: Boolean = false,
    val ink: Color = Color.White,
) {
    CLASSIC("经典", 256, 184),
    VINYL("黑胶", 564, 180, centered = true),
    TICKET("票根", 300, 236, 88, ink = Color(0xff242330)),
    POSTER("海报", 416, 314),
    SNAPSHOT("拍立得", 542, 316, 84, true, Color(0xff28272b)),
    QUOTE("引文", 260, 334, 96);

    val bodyWidth get() = CARD_WIDTH - pad * 2

    fun metadata(height: Float, hasCover: Boolean): Offset = when (this) {
        CLASSIC -> Offset(if (hasCover) 228f else 64f, 128f)
        VINYL -> Offset(540f, 454f)
        TICKET -> Offset(if (hasCover) 248f else 88f, 144f)
        POSTER -> Offset(pad.toFloat(), height - 212f)
        SNAPSHOT -> Offset(540f, height - 212f)
        QUOTE -> Offset(if (hasCover) 256f else 96f, height - 222f)
    }
}

private fun DrawScope.artwork(song: LyricsPresentation, x: Int, y: Int, w: Int, h: Int, radius: Float = 0f) {
    val bounds = RoundRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), radius, radius)
    clipPath(Path().apply { addRoundRect(bounds) }) {
        val cover = song.artwork
        if (cover == null) {
            val colors = song.palette.map { Color(it) }.takeIf { it.size >= 2 } ?: listOf(Color(0xff34415c), Color(0xffab7091))
            drawRect(Brush.linearGradient(colors, Offset(bounds.left, bounds.top), Offset(bounds.right, bounds.bottom)))
            drawCircle(Color.White.copy(.18f), h * .42f, Offset(x + w * .72f, y + h * .45f))
        } else {
            val scale = minOf(cover.width.toFloat() / w, cover.height.toFloat() / h)
            val width = (w * scale).roundToInt().coerceIn(1, cover.width)
            val height = (h * scale).roundToInt().coerceIn(1, cover.height)
            drawImage(cover, IntOffset((cover.width - width) / 2, (cover.height - height) / 2),
                IntSize(width, height), IntOffset(x, y), IntSize(w, h), filterQuality = FilterQuality.High)
        }
    }
}

internal fun DrawScope.drawShareDesign(template: ShareTemplate, song: LyricsPresentation) {
    val base = Color(song.palette.firstOrNull() ?: 0xff283653.toInt())
    val accent = Color(song.palette.lastOrNull() ?: base.toArgb())
    val height = size.height
    fun dark(color: Color) = lerp(color, Color.Black, .46f)
    when (template) {
        ShareTemplate.CLASSIC -> {
            val end = if (accent.luminance() > .2f) dark(accent) else accent
            drawRect(Brush.linearGradient(listOf(lerp(base, Color.Black, .32f), end)))
            if (song.artwork != null) artwork(song, 64, 64, 128, 128, 24f)
        }
        ShareTemplate.VINYL -> {
            drawRect(Brush.verticalGradient(listOf(dark(accent), Color(0xff171622)), endY = 1200f))
            val center = Offset(540f, 204f)
            drawCircle(Color(0xff101014), 168f, center)
            for (r in 86..162 step 6) drawCircle(Color.White.copy(.105f), r.toFloat(), center, style = Stroke(2f))
            val shine = Color.White.copy(.23f)
            val clear = Color.White.copy(0f)
            drawCircle(Brush.sweepGradient(listOf(clear, shine, clear, clear, clear, shine, clear, clear, clear), center),
                166f, center)
            artwork(song, 460, 124, 160, 160, 80f)
            drawCircle(Color(0xff101014), 10f, center)
        }
        ShareTemplate.TICKET -> {
            drawRect(Color(0xffffe5ae))
            drawRect(Color(0xffe25936), size = Size(1080f, 20f))
            if (song.artwork != null) artwork(song, 88, 80, 128, 128)
            for (y in listOf(250f, height - 182f)) {
                for (x in 52..1010 step 34) {
                    drawLine(template.ink.copy(.48f), Offset(x.toFloat(), y), Offset(x + 18f, y), 3f)
                }
                for (x in listOf(0f, 1080f)) drawCircle(template.ink, 30f, Offset(x, y))
            }
            var x = 800f
            for (width in listOf(6, 3, 10, 3, 5, 12, 3, 3, 8, 4, 12, 4, 6, 3, 10, 5, 3, 9)) {
                drawRect(template.ink, Offset(x, height - 128f), Size(width.toFloat(), 84f))
                x += width + 5f
            }
        }
        ShareTemplate.POSTER -> {
            drawRect(dark(base))
            val edge = minOf(height, 1200f)
            artwork(song, 0, 0, CARD_WIDTH, edge.toInt())
            drawRect(Brush.verticalGradient(0f to Color.Transparent, .38f to Color.Black.copy(.55f),
                1f to dark(base), endY = edge))
        }
        ShareTemplate.SNAPSHOT -> {
            drawRect(Color(0xfff7f6ef))
            artwork(song, 48, 48, 984, 426)
        }
        ShareTemplate.QUOTE -> {
            drawRect(Color(0xff242253))
            val lilac = Color(0xffc6baff)
            for (x in listOf(134f, 226f)) {
                drawCircle(lilac, 38f, Offset(x, 172f))
                drawArc(lilac, 180f, 78f, false, Offset(x - 28f, 84f), Size(144f, 174f), style = Stroke(20f))
            }
            drawLine(lilac, Offset(96f, height - 326f), Offset(984f, height - 326f), 3f)
            if (song.artwork != null) artwork(song, 96, height.toInt() - 286, 128, 128, 64f)
        }
    }
}

/** Use the same artwork and margins at thumbnail size, with strokes in place of illegible glyphs. */
internal fun DrawScope.drawShareThumbnail(template: ShareTemplate, song: LyricsPresentation) {
    drawShareDesign(template, song)
    fun bar(x: Float, y: Float, width: Float, thickness: Float, alpha: Float) {
        drawRoundRect(template.ink.copy(alpha), Offset(x, y), Size(width, thickness), CornerRadius(thickness / 2))
    }
    val meta = template.metadata(size.height, song.artwork != null)
    bar(if (template.centered) 366f else meta.x, meta.y - 46, 348f, 40f, .9f)
    bar(if (template.centered) 430f else meta.x, meta.y + 20, 220f, 28f, .65f)
    val middle = (size.height + template.top - template.bottom) / 2
    for ((index, width) in listOf(658f, 806f, 480f).withIndex()) {
        val x = if (template.centered) (size.width - width) / 2 else template.pad.toFloat()
        bar(x, middle - 130 + index * 96, width, 60f, 1f)
    }
    bar(if (template.centered) 344f else template.pad.toFloat(), size.height - 100, 392f, 34f, .7f)
}
