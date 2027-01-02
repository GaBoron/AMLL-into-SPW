package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

internal val harborLight = Color(0xff85edff)
private val lamp = Color(0xffffb777)
private val night = Color(0xff060f25)
private const val WATER = .63f

private val harborRandomSeeds = Random(65).let { rng ->
    val rippleDepth = FloatArray(270)
    val rippleJitter = FloatArray(270)
    for (i in 0 until 270) {
        rippleDepth[i] = rng.nextFloat()
        rippleJitter[i] = rng.nextFloat() - .5f
    }
    val rainPhase = FloatArray(148)
    val rainX = FloatArray(148)
    val rainLen = FloatArray(148)
    for (i in 0 until 148) {
        rainPhase[i] = rng.nextFloat()
        rainX[i] = rng.nextFloat()
        rainLen[i] = .5f + rng.nextFloat()
    }
    HarborSeeds(rippleDepth, rippleJitter, rainPhase, rainX, rainLen)
}

private class HarborSeeds(
    val rippleDepth: FloatArray,
    val rippleJitter: FloatArray,
    val rainPhase: FloatArray,
    val rainX: FloatArray,
    val rainLen: FloatArray,
)

@Composable
internal fun HarborBackdrop(position: () -> Long) {
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val w = size.width
        val h = size.height
        val shoreline = h * WATER
        drawRect(Brush.verticalGradient(0f to night, .33f to Color(0xff25426b),
            .54f to Color(0xff99618b), WATER to Color(0xffffae86), 1f to night))
        val moon = Offset(w * .828f, h * .19f)
        val radius = size.minDimension * .041f
        drawCircle(Brush.radialGradient(listOf(Color(0xadddf9ff), Color(0x005790ff)), moon, radius * 4f),
            radius * 4f, moon)
        drawCircle(Color(0xffd3eeff), radius, moon)
        drawCity(shoreline)
        drawBridge(shoreline)
        drawRect(Brush.verticalGradient(listOf(Color(0xff374b72), Color(0xff132944), night), shoreline, h),
            Offset(0f, shoreline), Size(w, h - shoreline))
        repeat(12) { i ->
            val x = w * (i + .5f) / 12
            val point = Offset(x, shoreline)
            val color = if (i % 3 == 1) lamp else harborLight
            drawCircle(Brush.radialGradient(listOf(color.copy(alpha = .32f), Color.Transparent),
                point, radius * 1.7f), radius * 1.7f, point)
            drawCircle(color, radius * .06f, point)
        }
        // Reserve a dark band for the lyric strokes and low dock without obscuring the shore.
        drawRect(Brush.horizontalGradient(0f to Color.Transparent, .35f to Color(0x9a051026),
            .65f to Color(0x9a051026), 1f to Color.Transparent))
    }
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val ms = position()
        val seeds = harborRandomSeeds
        val rippleBasePhase = ms.mod(4800) * .001309f
        val rippleStroke = maxOf(1f, h * .0019f)
        for (i in 0 until 270) {
            val strip = i % 12
            val depth = seeds.rippleDepth[i]
            val x = w * (strip + .5f) / 12 + seeds.rippleJitter[i] * w * (.019f + depth * .07f)
            val y = h * (WATER + depth * depth * (1f - WATER))
            val wave = sin(rippleBasePhase + i * .69f)
            val span = w * (.002f + .013f * depth) * (1f + wave * .65f)
            val color = if (strip % 3 == 1) lamp else harborLight
            val alpha = (.22f + .2f * wave) * (1f - .83f * depth)
            drawLine(color.copy(alpha = alpha), Offset(x - span, y), Offset(x + span, y),
                rippleStroke, StrokeCap.Round)
        }
        val rainStroke = maxOf(.8f, h * .0012f)
        for (i in 0 until 148) {
            val layer = i % 4
            val period = 1750 - layer * 310
            val y = ((ms.mod(period) / period.toFloat() + seeds.rainPhase[i]) % 1f)
            val x = seeds.rainX[i] * (w + .17f * h) - y * h * .17f
            val top = Offset(x, y * h * 1.08f - h * .08f)
            val length = h * (.013f + layer * .009f) * seeds.rainLen[i]
            drawLine(Color.White.copy(alpha = .042f + layer * .021f), top, top + Offset(-length * .17f, length),
                rainStroke)
        }
    }
}

private fun DrawScope.drawCity(shoreline: Float) {
    val random = Random(522)
    val w = size.width
    val h = size.height
    repeat(3) { layer ->
        var x = 0f
        val tint = when (layer) {
            0 -> Color(0xff564971)
            1 -> Color(0xff22335b)
            else -> night
        }
        while (x < w) {
            val width = maxOf(4f, h * (.018f + random.nextFloat() * .044f))
            val height = h * (.06f + .21f * random.nextFloat() * (.52f + abs(x / w - .5f)) - .024f * layer)
            val top = shoreline - height
            drawRect(tint, Offset(x, top), Size(width + 1f, height))
            if (layer == 1 && random.nextBoolean()) {
                val end = Offset(x + width * .5f, top - .05f * h)
                drawLine(tint, Offset(end.x, top), end, 2f)
                drawCircle(Color(0xffff7375), h * .0019f, end)
            }
            val light = if (random.nextBoolean()) lamp else harborLight
            repeat((height / (h * .011f)).toInt()) { j ->
                if (random.nextBoolean()) {
                    val point = Offset(x + width * .16f, top + (j + .65f) * h * .011f)
                    drawRect(light.copy(alpha = .15f + random.nextFloat() * .45f), point,
                        Size(width * (.1f + random.nextFloat() * .55f), h * .003f))
                }
            }
            x += width
        }
    }
}

private fun DrawScope.drawBridge(shoreline: Float) {
    val w = size.width
    val h = size.height
    val deck = h * .532f
    for (side in listOf(.153f, .847f)) {
        val x = side * w
        val height = h * .326f
        for (direction in listOf(-1f, 1f)) {
            val pole = Offset(x + direction * h * .01f, height)
            drawLine(night, pole, Offset(pole.x, shoreline), .011f * h)
            drawCircle(lamp, h * .0036f, pole)
            repeat(2) { j ->
                val y = height + (j + 1) * h * .058f
                drawLine(night, Offset(x - h * .011f, y), Offset(x + h * .011f, y), .009f * h)
            }
            var prev = Offset(x, height + .021f * h)
            repeat(36) { i ->
                val t = (i + 1) / 36f
                val point = Offset(x + direction * w * .347f * t, deck - h * (.015f + .17f * (1 - t) * (1 - t)))
                drawLine(night, prev, point, h * .003f)
                drawLine(night, point, Offset(point.x, deck), h * .0013f)
                drawCircle(lamp.copy(alpha = .19f), h * .0065f, point)
                drawCircle(lamp, h * .0028f, point)
                prev = point
            }
        }
    }
    drawLine(night, Offset(0f, deck), Offset(w, deck), h * .014f)
    drawLine(lamp, Offset(0f, deck - h * .007f), Offset(w, deck - h * .007f), h * .0013f)
}

internal fun DrawScope.drawHarborCover(art: ImageBitmap?) {
    val edge = Offset(32f, 32f)
    val frame = Size(936f, 936f)
    drawRoundRect(Color(0xff142439), edge, frame, CornerRadius(64f))
    drawRoundRect(Brush.linearGradient(listOf(harborLight, Color(0x3020507c), lamp), Offset.Zero,
        Offset(1000f, 1000f)), edge, frame, CornerRadius(64f), style = Stroke(9f))
    drawJacket(art, 92, 92, 816)
    for (x in listOf(63f, 937f)) for (y in listOf(132f, 868f)) drawCircle(harborLight, 9f, Offset(x, y))
}
