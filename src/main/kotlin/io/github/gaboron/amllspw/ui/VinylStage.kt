package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*

private val brass = Color(0xffffcd87)

@Composable
internal fun VinylBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        if (size.isEmpty()) return@Canvas
        val light = Offset(size.width * .18f, size.height * .16f)
        drawRect(Brush.radialGradient(listOf(Color(0xff9c5738), Color(0xff48201f),
            Color(0xff1c1019), Color(0xff0c0a11)), light, size.maxDimension * .96f))
        // Fine concentric engravings, with light caught along one edge.
        val axis = Offset(size.width * .215f, size.height * .36f)
        val step = size.minDimension * .018f
        for (i in 1..39) {
            drawCircle(brass.copy(alpha = if (i % 7 == 0) .14f else .037f), step * i, axis,
                style = Stroke(density * .7f))
        }
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color(0x900c0810))))
        repeat(84) { i ->
            val point = Offset(size.width * ((i * 2137 % 977) / 977f), size.height * ((i * 4297 % 661) / 661f))
            drawCircle(brass.copy(alpha = .12f + (i % 5) * .054f), density * (.45f + (i % 3) * .37f), point)
        }
    }
}

private val vinylShadowBrush = Brush.radialGradient(
    listOf(Color.Black, Color(0xb8000000), Color.Transparent), Offset(500f, 530f), 565f)
private val vinylDiscBrush = Brush.sweepGradient(
    listOf(Color(0xff16151b), Color(0xff373038), Color(0xff09090b),
        Color(0xff26252c), Color(0xff09090e), Color(0xff16151b)), stageCenter)
private val vinylSheenBrush = Brush.sweepGradient(
    0f to Color.Transparent, .08f to Color.Transparent, .13f to Color(0x42fff4df),
    .18f to Color.Transparent, .33f to Color(0x13000000), .55f to Color.Transparent,
    .61f to Color(0x4bfff5d7), .665f to Color.Transparent, .84f to Color(0x23dfdfff),
    1f to Color.Transparent, center = stageCenter)
private val tonearmMetalBrush = Brush.linearGradient(
    listOf(Color(0xff915431), Color(0xffffedc3), Color(0xffc68947), Color(0xffffdda2)),
    Offset(860f, 40f), Offset(947f, 130f))
private val vinylCropPath by lazy { Path().apply { addOval(Rect(stageCenter, 250f)) } }
private val vinylStroke3 = Stroke(3f)
private val vinylStroke14 = Stroke(1.4f)
private val vinylStroke7 = Stroke(7f)
private val vinylGrooveColors = Array(61) { i ->
    Color.White.copy(alpha = when {
        i % 13 == 0 -> .25f
        i % 3 == 0 -> .11f
        else -> .055f
    })
}

internal fun DrawScope.drawVinyl(art: ImageBitmap?, ms: Long, duration: Long) {
    val c = stageCenter
    val radius = 469f
    drawCircle(vinylShadowBrush, 565f, Offset(500f, 530f))
    drawCircle(Color(0xff170e15), 479f, c)
    drawCircle(brass.copy(alpha = .7f), 477f, c, style = vinylStroke3)
    drawCircle(vinylDiscBrush, radius, c)
    for (i in 0..60) {
        drawCircle(vinylGrooveColors[i], radius - 10f - i * 3.1f, c, style = vinylStroke14)
    }
    drawCircle(vinylSheenBrush, radius, c)
    drawCircle(Color(0xff0b0b0e), 268f, c)
    drawCircle(brass, 260f, c, style = vinylStroke3)
    rotate((ms % 18_000L) * .02f, c) {
        clipPath(vinylCropPath) { drawJacket(art, 250, 250, 500) }
        repeat(3) { i ->
            drawArc(brass.copy(alpha = .8f), 110f + i * 4f, 2f, false, Offset(49f, 49f),
                Size(902f, 902f), style = vinylStroke7)
        }
    }
    drawCircle(Color(0x88000000), 31f, c)
    drawCircle(brass, 20f, c)
    drawCircle(Color(0xff2d1d14), 10f, c)
    drawTonearm(if (duration > 0) (ms.toFloat() / duration).coerceIn(0f, 1f) else 0f)
}

private fun DrawScope.drawTonearm(progress: Float) {
    val pivot = Offset(905f, 88f)
    drawCircle(Color(0xff22171b), 74f, pivot)
    drawCircle(tonearmMetalBrush, 66f, pivot)
    drawCircle(Color(0xff35241b), 53f, pivot)
    // The contact point travels from the outer groove toward the label on a fixed-radius arm.
    rotate(-15f + 21f * progress, pivot) {
        val bend = Offset(910f, 360f)
        val head = Offset(856f, 449f)
        fun arm(color: Color, width: Float) {
            drawLine(color, pivot, bend, width, StrokeCap.Round)
            drawLine(color, bend, head, width, StrokeCap.Round)
        }
        translate(6f, 12f) { arm(Color(0x92000000), 29f) }
        arm(Color(0xff523520), 23f)
        arm(Color(0xffe8b670), 17f)
        translate(-4f) { arm(Color(0xffffedcc), 5f) }
        rotate(30f, head) {
            drawRoundRect(Color(0xff120f11), head - Offset(23f, 29f), Size(46f, 88f), CornerRadius(8f))
            drawRoundRect(brass, head - Offset(19f, 28f), Size(38f, 58f), CornerRadius(5f))
            drawLine(Color(0xff673b1d), head - Offset(0f, 18f), head + Offset(0f, 19f), 5f)
        }
    }
    drawCircle(tonearmMetalBrush, 39f, pivot)
    drawCircle(Color(0xff654421), 16f, pivot)
    drawCircle(brass, 10f, pivot)
}
