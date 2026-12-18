package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlin.math.sqrt

private val stock = Color(0xfffff3d6)
private val ink = Color(0xff232423)
private val red = Color(0xffed4a20)

@Composable
internal fun TapeBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.linearGradient(listOf(Color(0xfffff6dc), Color(0xfff1e9d5), Color(0xffdbd3bd))))
        val step = size.minDimension * .036f
        if (step < 1f) return@Canvas
        for (i in 0..(size.width / step).toInt()) {
            drawLine(ink.copy(.049f), Offset(step * i, 0f), Offset(step * i, size.height), density * .7f)
        }
        for (i in 0..(size.height / step).toInt()) {
            drawLine(ink.copy(.049f), Offset(0f, step * i), Offset(size.width, step * i), density * .7f)
        }
        val corner = Offset(size.width, if (size.width < size.height) -step * 6f else 0f)
        repeat(4) { i ->
            drawCircle(listOf(red, Color(0xffff812b), Color(0xfff8bc45), ink)[i],
                step * (7.6f - i * 1.35f), corner, style = Stroke(step * 1.2f))
        }
        drawRect(red, Offset(0f, size.height * .14f), Size(step * .36f, size.height * .72f))
    }
}

internal class TapeLabel(val side: TextLayoutResult, val type: TextLayoutResult, val brand: TextLayoutResult)

@Composable
internal fun rememberTapeLabel(): TapeLabel {
    val measurer = rememberTextMeasurer()
    return remember(measurer) {
        fun text(value: String, size: Int) = measurer.measure(value,
            TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = size.sp))
        TapeLabel(text("A", 56), text("TYPE I   /   NORMAL", 23), text("STEREO", 36))
    }
}

internal fun DrawScope.drawTape(art: ImageBitmap?, ms: Long, duration: Long, label: TapeLabel) {
    rotate(-6f, stageCenter) {
        for (i in 1..10) {
            val inset = i * 4f
            drawRoundRect(Color(0x120f0a00), Offset(38f - inset, 220f + i * 2f),
                Size(924f + inset * 2, 586f + inset), CornerRadius(46f + inset))
        }
        drawRoundRect(ink, Offset(25f, 202f), Size(950f, 605f), CornerRadius(34f))
        drawRoundRect(Color(0xff50514b), Offset(30f, 204f), Size(940f, 580f), CornerRadius(30f))
        drawRoundRect(Brush.linearGradient(listOf(Color(0xff41413e), Color(0xff16181a), Color(0xff2e302f)),
            Offset(0f, 200f), Offset(250f, 810f)), Offset(36f, 211f), Size(928f, 576f), CornerRadius(26f))
        for (i in 0..56) {
            drawLine(Color(0x0dffffff), Offset(52f, 223f + 9.7f * i), Offset(949f, 223f + 9.7f * i), 3f)
        }
        drawRoundRect(stock, Offset(83f, 246f), Size(834f, 405f), CornerRadius(20f))
        drawRoundRect(ink, Offset(108f, 269f), Size(76f, 76f), CornerRadius(8f))
        fun labelAt(text: TextLayoutResult, x: Float, y: Float, height: Float, color: Color) {
            val factor = height / text.size.height
            val origin = Offset(x, y)
            scale(factor, factor, origin) { drawText(text, color, topLeft = origin) }
        }
        labelAt(label.side, 124f, 267f, 78f, stock)
        labelAt(label.brand, 201f, 259f, 52f, red)
        labelAt(label.type, 202f, 310f, 33f, ink)
        drawJacket(art, 781, 257, 124)
        drawRect(ink, Offset(433f, 284f), Size(316f, 4f))
        drawRect(ink, Offset(540f, 329f), Size(209f, 4f))
        val stripes = listOf(Color(0xfff9b436), Color(0xffff7624), red)
        stripes.forEachIndexed { i, color ->
            drawRect(color, Offset(83f, 388f + i * 73f), Size(834f, 74f))
        }
        drawRoundRect(ink, Offset(194f, 383f), Size(612f, 202f), CornerRadius(101f))
        drawRoundRect(Color(0xff100e0d), Offset(206f, 395f), Size(588f, 178f), CornerRadius(89f))
        drawRoundRect(Color(0xffa5a393), Offset(387f, 434f), Size(226f, 100f), CornerRadius(12f))
        // Wound area is proportional to tape length. Integrate inverse radius for continuous reel angles.
        val progress = if (duration > 0) (ms.toDouble() / duration).coerceIn(0.0, 1.0) else .5
        fun radius(amount: Double) = sqrt(80.0 * 80.0 + 112.0 * 112.0 * amount)
        val left = radius(1 - progress)
        val right = radius(progress)
        clipRect(387f, 434f, 613f, 534f) {
            drawCircle(ink, left.toFloat(), Offset(375f, 484f))
            drawCircle(ink, right.toFloat(), Offset(625f, 484f))
            repeat(9) { i ->
                val x = 420f + i * 20f
                drawLine(stock, Offset(x, 438f), Offset(x, if (i % 2 == 0) 466f else 452f), 3f)
            }
        }
        drawReel(Offset(300f, 484f), (ms * 13.0 / (radius(1.0) + left) % 360).toFloat())
        drawReel(Offset(700f, 484f), (ms * 13.0 / (80.0 + right) % 360).toFloat())
        val guide = Path().apply {
            moveTo(185f, 789f)
            lineTo(231f, 678f)
            lineTo(769f, 678f)
            lineTo(815f, 789f)
            close()
        }
        drawPath(guide, Color(0xff363734))
        drawPath(guide, Color(0xff141618), style = Stroke(6f))
        for (x in listOf(271f, 371f, 629f, 729f)) {
            val point = Offset(x, if (x == 271f || x == 729f) 744f else 734f)
            drawCircle(Color(0xff151512), 24f, point)
            drawCircle(stock, 15f, point)
        }
        for (x in listOf(61f, 939f)) for (y in listOf(240f, 751f)) {
            val point = Offset(x, y)
            drawCircle(Color.Black, 19f, point)
            drawCircle(Color(0xffbdbdb7), 13f, point)
            rotate(x + y, point) {
                drawLine(ink, point - Offset(10f, 0f), point + Offset(10f, 0f), 5f)
            }
        }
    }
}

private fun DrawScope.drawReel(point: Offset, angle: Float) {
    drawCircle(Color(0xff50463b), 81f, point, style = Stroke(4f))
    drawCircle(stock, 67f, point)
    drawCircle(ink, 50f, point)
    repeat(6) { tooth ->
        rotate(angle + tooth * 60f, point) {
            drawRect(stock, point - Offset(10f, 56f), Size(20f, 24f))
        }
    }
}
