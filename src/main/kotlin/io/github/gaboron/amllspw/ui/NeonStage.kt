package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val cyan = Color(0xff5dfcff)
private val violet = Color(0xff7950ff)
private val pink = Color(0xffff4ebc)

private val neonRingBrush = Brush.sweepGradient(listOf(pink, violet, cyan, violet, pink), stageCenter)
private val neonGlowBrush = Brush.radialGradient(listOf(violet, Color(0x8a6e40ff), Color.Transparent), stageCenter, 590f)
private val neonMaskPath by lazy { Path().apply { addRoundRect(RoundRect(260f, 260f, 740f, 740f, CornerRadius(11f))) } }
private val neonStroke4 = Stroke(4f)
private val neonStroke5 = Stroke(5f, cap = StrokeCap.Round)
private val neonStroke15 = Stroke(15f, cap = StrokeCap.Round)
private val neonDirs48 = Array(96) { i ->
    val angle = (i + .5) * PI / 48 + PI * .5
    Offset(cos(angle).toFloat(), sin(angle).toFloat())
}

@Composable
internal fun NeonBackdrop(spectrum: PlayerSpectrumMotion?, position: () -> Long) {
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        if (size.isEmpty()) return@Canvas
        val w = size.width
        val h = size.height
        val horizon = h * .48f
        val sky = Offset(w * .23f, horizon)
        drawRect(Brush.verticalGradient(0f to Color(0xff08081f), .34f to Color(0xff261150),
            .475f to Color(0xff691455), .5f to Color(0xff1a0d39), 1f to Color(0xff07041c)))
        drawRect(Brush.radialGradient(listOf(Color(0xbbff2873), Color.Transparent), sky, h * .61f))
        repeat(136) { i ->
            val point = Offset(w * (i * 657 % 827) / 827f, horizon * (i * 359 % 227) / 227f)
            drawCircle(Color.White.copy(.18f + (i % 5) * .11f), density * (.35f + (i % 3) * .31f), point)
        }
        val grid = Brush.verticalGradient(listOf(pink.copy(.7f), violet.copy(.5f), cyan.copy(.6f)), horizon, h)
        for (i in -18..18) {
            drawLine(grid, Offset(sky.x + i * w * .014f, horizon), Offset(sky.x + i * w * .13f, h), density)
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        if (size.isEmpty()) return@Canvas
        val w = size.width
        val h = size.height
        val horizon = h * .48f
        val grid = Brush.verticalGradient(listOf(pink.copy(.7f), violet.copy(.5f), cyan.copy(.6f)), horizon, h)
        val phase = (position() % 2000) / 2000f
        for (i in 0..11) {
            val z = (i + phase) / 12f
            val y = horizon + z * z * (h - horizon)
            drawLine(grid, Offset(0f, y), Offset(w, y), density * (1f + z))
        }
        val strength = spectrum?.bassExpansion() ?: 0f
        drawLine(pink.copy(.85f), Offset(0f, horizon), Offset(w, horizon), density * (1.5f + strength * 3f))
        // Shade the lyrics and transport without suppressing the glow around the sleeve.
        drawRect(Brush.horizontalGradient(0f to Color.Transparent, .26f to Color.Transparent,
            .54f to Color(0xa309082c), 1f to Color(0xe9060721)))
        drawRect(Brush.verticalGradient(.32f to Color.Transparent, .58f to Color(0x9805051d),
            .8f to Color(0xb005051d), 1f to Color(0x6805051d)))
        if (w < h) drawRect(Color(0x530b0822))
    }
}

internal fun DrawScope.drawNeonCover(art: ImageBitmap?, ms: Long, spectrum: PlayerSpectrumMotion?) {
    val c = stageCenter
    val pulse = spectrum?.bassExpansion() ?: 0f
    drawCircle(neonGlowBrush, 590f, c)
    val base = 388f + 14f * pulse
    // Mirror bass at the bottom and treble at the top. Without FFT data only the dial remains.
    val bands = spectrum?.bands ?: 48
    val dirs = if (bands == 48) neonDirs48 else null
    repeat(bands * 2) { i ->
        val index = if (i < bands) i else 2 * bands - i - 1
        val dir = dirs?.get(i) ?: run {
            val angle = (i + .5) * PI / bands + PI * .5
            Offset(cos(angle).toFloat(), sin(angle).toFloat())
        }
        val energy = spectrum?.level(index) ?: 0f
        drawLine(neonRingBrush, c + dir * base, c + dir * (base + 16f + 108f * energy), 13f, StrokeCap.Round)
    }
    drawCircle(neonRingBrush, base - 21f, c, style = neonStroke4)
    rotate((ms % 24_000L) * .015f, c) {
        repeat(3) { i ->
            drawArc(if (i == 0) cyan else pink, 120f * i, 46f, false,
                Offset(34f, 34f), Size(932f, 932f), style = neonStroke5)
            drawArc(Color.White, 120f * i, 1f, false,
                Offset(34f, 34f), Size(932f, 932f), style = neonStroke15)
        }
    }
    rotate(-8f, c) {
        drawRoundRect(pink, Offset(232f, 270f), Size(504f, 504f), CornerRadius(25f))
        drawRoundRect(cyan, Offset(264f, 229f), Size(504f, 504f), CornerRadius(25f))
        drawRoundRect(Color(0xff150825), Offset(246f, 246f), Size(508f, 508f), CornerRadius(19f))
        clipPath(neonMaskPath) { drawJacket(art, 260, 260, 480) }
    }
}
