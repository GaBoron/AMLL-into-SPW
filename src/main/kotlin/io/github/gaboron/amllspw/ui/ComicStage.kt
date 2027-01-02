package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.cos
import kotlin.math.sin

internal val comicInk = Color(0xff181429)
internal val comicPink = Color(0xffff6592)
private val aqua = Color(0xff44e5e1)
private val paper = Color(0xfffffbec)

@Composable
internal fun ComicBackdrop() {
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val w = size.width
        val h = size.height
        val focus = Offset(w * .735f, h * .34f)
        drawRect(Brush.linearGradient(listOf(Color(0xffffee85), Color(0xffffcd36)), Offset.Zero, Offset(w, h)))
        val length = size.maxDimension * 1.6f
        repeat(32) { i ->
            rotate(i * 11.25f, focus) {
                drawPath(Path().apply {
                    moveTo(focus.x, focus.y)
                    lineTo(focus.x + length, focus.y - length * .04f)
                    lineTo(focus.x + length, focus.y + length * .04f)
                    close()
                }, Color(0x47ff9d26))
            }
        }
        val spacing = maxOf(8f, size.minDimension / 64f)
        val dots = buildList {
            for (i in 0..(h / spacing).toInt()) {
                for (j in 0..(w / spacing).toInt()) {
                    val x = (j + (i % 2) * .5f) * spacing
                    val y = i * spacing
                    if (x + y < w * .48f || x + y > w + h * .49f) add(Offset(x, y))
                }
            }
        }
        drawPoints(dots, PointMode.Points, Color(0x3da44634), spacing * .39f, StrokeCap.Round)
    }
}

private fun burst(center: Offset, radius: Float, points: Int) = Path().apply {
    repeat(points * 2) { i ->
        val angle = i * 3.1415927f / points
        val r = if (i % 2 == 1) radius * .73f else radius
        val p = center + Offset(cos(angle), sin(angle)) * r
        if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
    }
    close()
}

private val comicBackingBase by lazy { burst(stageCenter, 479f, 14) }
private val comicStickerPos = Offset(813f, 769f)
private val comicStickerStar by lazy { burst(comicStickerPos, 157f, 12) }
private val comicStroke10 = Stroke(10f)
private val comicStroke13 = Stroke(13f, cap = StrokeCap.Round)

internal fun DrawScope.drawComicCover(art: ImageBitmap?, ms: Long) {
    val beat = sin(ms.mod(2000) * .0031415927f)
    val factor = (479f + 15f * beat) / 479f
    scale(factor, factor, stageCenter) {
        drawPath(comicBackingBase, aqua)
        drawPath(comicBackingBase, comicInk, style = Stroke(9f / factor))
    }
    rotate(7f, stageCenter) {
        drawRect(comicInk, Offset(149f, 149f), Size(702f, 702f))
        drawRect(comicPink, Offset(161f, 161f), Size(678f, 678f))
    }
    rotate(-6f, stageCenter) {
        drawRect(comicInk, Offset(141f, 145f), Size(746f, 746f))
        drawRect(paper, Offset(152f, 156f), Size(706f, 706f))
        drawRect(comicInk, Offset(180f, 184f), Size(650f, 650f))
        drawJacket(art, 189, 193, 632)
    }
    val sticker = comicStickerPos
    rotate(13f + 6f * beat, sticker) {
        drawPath(comicStickerStar, Color(0xffffed52))
        drawPath(comicStickerStar, comicInk, style = comicStroke10)
        drawOval(comicInk, sticker - Offset(47f, 58f), Size(24f, 52f))
        drawLine(comicInk, sticker + Offset(18f, -24f), sticker + Offset(51f, -42f), 15f, StrokeCap.Round)
        drawArc(comicInk, 12f, 156f, false, sticker - Offset(57f, 41f), Size(114f, 106f),
            style = comicStroke13)
    }
    rotate(-10f, Offset(184f, 140f)) {
        repeat(3) { i ->
            val pivot = Offset(184f, 140f)
            rotate(i * 43f - 47f, pivot) {
                drawLine(comicInk, pivot - Offset(0f, 24f), pivot - Offset(0f, 95f), 29f, StrokeCap.Round)
                drawLine(paper, pivot - Offset(0f, 24f), pivot - Offset(0f, 95f), 11f, StrokeCap.Round)
            }
        }
    }
}

/** Keep the tail and the outline on the same path so the join survives scaling and fading. */
internal fun DrawScope.paintSpeechBubble(row: LineLayout, content: LyricRowContent, height: Float, margin: Float,
    highlight: Float, opacity: Float) {
    var start = Float.POSITIVE_INFINITY
    var end = Float.NEGATIVE_INFINITY
    fun include(text: TextLayoutResult) {
        repeat(text.lineCount) {
            start = minOf(start, text.getLineLeft(it))
            end = maxOf(end, text.getLineRight(it))
        }
    }
    include(row.main)
    row.upperRomanization?.let { include(it) }
    content.auxiliary.forEach { include(it.layout) }
    if (start >= end) return
    val em = row.emPx
    val right = row.alignRight
    val amount = highlight.coerceIn(0f, 1f)
    val pad = minOf(em * .31f, margin * .42f)
    val l = start - pad
    val r = end + pad
    val t = -em * .065f
    val b = height - 5f
    val corner = minOf(em * .32f, (b - t) * .22f, (r - l) * .2f)
    val tip = (b - t) * .52f
    val bubble = Path().apply {
        moveTo(l + corner, t)
        lineTo(r - corner, t)
        quadraticTo(r, t, r, t + corner)
        if (right) {
            lineTo(r, tip - corner)
            lineTo(r + pad, tip + corner)
            lineTo(r, tip + corner * .38f)
        }
        lineTo(r, b - corner)
        quadraticTo(r, b, r - corner, b)
        lineTo(l + corner, b)
        quadraticTo(l, b, l, b - corner)
        if (!right) {
            lineTo(l, tip + corner * .38f)
            lineTo(l - pad, tip + corner)
            lineTo(l, tip - corner)
        }
        lineTo(l, t + corner)
        quadraticTo(l, t, l + corner, t)
        close()
    }
    val ink = comicInk.copy(alpha = opacity * (.42f + .58f * amount))
    val shadow = minOf(margin * .12f, em * (.04f + .075f * amount))
    translate(shadow, shadow) { drawPath(bubble, ink) }
    drawPath(bubble, lerp(paper, if (right) Color(0xffffacc5) else Color(0xff86fff2), amount).copy(alpha = opacity))
    drawPath(bubble, ink, style = Stroke(em * .058f, join = StrokeJoin.Round))
}
