package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.random.Random

private val ice = Color(0xffa6ebff)

internal class VectorLayout(style: AmllPlayerStyle, visible: Float) : StageDock(style) {
    override val titleSize = (h * .052f).coerceIn(16f, w * .04f + 16f)
    override val lyricSize = minOf(h * .046f, w * .032f).coerceAtLeast(15f)
    private val top = maxOf(36f, h * .115f)
    private val header = Rect(0f, top, w * .51f, top + titleSize * 3.2f)
    private val bottom = minOf(h * .77f, keys.top - 10f)
    private val padding = style.lyricDrawingPadding
    override val lyrics = Rect(w * .045f - padding, header.bottom + 4f,
        minOf(w * .36f + padding, w * .39f), minOf(bottom, volume.top - 6f))
    override val focus = .48f
    override val lyricAlpha = ((visible - .65f) / .35f).coerceIn(0f, 1f)

    private fun panel(cx: Float, width: Float, room: Float): Rect {
        val height = minOf(width / 1.85f, room).coerceAtLeast(1f)
        val half = minOf(width / 2, height * 1.2f)
        return Rect(cx - half, bottom - height, cx + half, bottom)
    }
    override val cover = lerp(
        panel(w * .5f, w * .74f, bottom - header.bottom - 12f),
        panel(w * .69f, w * .59f, bottom - maxOf(h * .23f, header.top)),
        visible,
    )

    @Composable
    override fun Header(info: @Composable () -> Unit) {
        Box(header.frame().drawBehind {
            val edge = size.width
            val depth = size.height
            val ribbon = Path().apply {
                lineTo(edge, 0f)
                lineTo(edge - depth * .56f, depth)
                lineTo(0f, depth)
                close()
            }
            clipPath(ribbon) {
                drawRect(Brush.horizontalGradient(listOf(Color(0xde052246), Color(0x883480ab), Color(0x002690ff))))
                for (i in 0..12) {
                    val x = i * depth * .56f
                    drawLine(ice.copy(.26f), Offset(x, 0f), Offset(x + depth * .56f, depth))
                    drawLine(ice.copy(.26f), Offset(x, 0f), Offset(x - depth * .56f, depth))
                }
                drawPath(ribbon, ice, style = Stroke(2.dp.toPx()))
            }
        }.padding(start = (w * .03f).dp, end = (w * .095f).dp),
            contentAlignment = Alignment.CenterStart) { info() }
    }
}

internal fun Modifier.vectorPlayKey() = drawBehind {
    val hex = Path().apply {
        val w = size.width
        val h = size.height
        moveTo(w * .25f, 0f)
        lineTo(w * .75f, 0f)
        lineTo(w, h / 2)
        lineTo(w * .75f, h)
        lineTo(w * .25f, h)
        lineTo(0f, h / 2)
        close()
    }
    drawCircle(Brush.radialGradient(listOf(Color(0xffff524b), Color.Transparent), radius = size.width), size.width)
    drawPath(hex, Color(0xffb43342))
    drawPath(hex, Color(0xffffbbb1), style = Stroke(1.dp.toPx()))
}

internal fun DrawScope.drawVectorCover(art: ImageBitmap?) {
    val w = size.width
    val h = size.height
    if (size.isEmpty()) return
    val cut = minOf(h * .56f, w * .28f)
    val frame = Path().apply {
        moveTo(cut, 0f)
        lineTo(w, 0f)
        lineTo(w - cut, h)
        lineTo(0f, h)
        close()
    }
    val stroke = maxOf(1f, h * .009f)
    for (i in 1..10) {
        drawPath(frame, ice.copy(.042f), style = Stroke(stroke * i * 2, join = StrokeJoin.Round))
    }
    clipPath(frame) {
        if (art == null) {
            val edge = ceil(maxOf(w, h)).toInt()
            drawJacket(null, ((w - edge) / 2).toInt(), ((h - edge) / 2).toInt(), edge)
        } else {
            // Crop once to the panel aspect so wide artwork keeps its full horizontal field.
            val scale = maxOf(w / art.width, h / art.height)
            val width = (w / scale).toInt().coerceAtLeast(1)
            val height = (h / scale).toInt().coerceAtLeast(1)
            drawImage(art, IntOffset((art.width - width) / 2, (art.height - height) / 2),
                IntSize(width, height), IntOffset.Zero, IntSize(w.toInt(), h.toInt()),
                filterQuality = FilterQuality.Medium)
        }
        drawRect(Brush.verticalGradient(listOf(Color(0x38274671), Color.Transparent, Color(0x45203860))))
    }
    drawPath(frame, Color(0xffdcf8ff), style = Stroke(stroke))
}

@Composable
internal fun VectorBackdrop(spectrum: PlayerSpectrumMotion?, position: () -> Long) {
    Box(Modifier.fillMaxSize().drawWithCache {
        val w = size.width
        val h = size.height
        val random = Random(47)
        val mesh = Path()
        val facets = Path()
        val step = maxOf(h / 5, w / 12, 1f)
        fun row(y: Int) = Array(16) { x ->
            Offset((x - 1.5f + random.nextFloat() * .86f) * step,
                (y - .5f + random.nextFloat() * .85f) * step)
        }
        var upper = row(-1)
        for (y in 0..6) {
            val lower = row(y)
            for (x in 1..upper.lastIndex) {
                val a = upper[x - 1]
                val b = upper[x]
                val c = lower[x - 1]
                mesh.moveTo(a.x, a.y)
                mesh.lineTo(b.x, b.y)
                mesh.lineTo(c.x, c.y)
                mesh.close()
                if (random.nextBoolean()) {
                    facets.moveTo(a.x, a.y)
                    facets.lineTo(b.x, b.y)
                    facets.lineTo(c.x, c.y)
                    facets.close()
                }
            }
            upper = lower
        }
        val sky = Brush.verticalGradient(listOf(Color(0xff03040a), Color(0xff292635), Color(0xff05050a)))
        val wave = Path()
        val bars = Path()
        onDrawBehind {
            if (size.isEmpty()) return@onDrawBehind
            drawRect(sky)
            drawPath(facets, Color(0x70000000))
            drawPath(mesh, Color(0x40d7ebff), style = Stroke(.8.dp.toPx()))
            if (spectrum == null) return@onDrawBehind
            val phase = position().mod(6000L) * .0010471976f
            val bass = spectrum.bassExpansion().coerceIn(0f, 1f)
            if (bass > 0f) {
                val at = h * (.5f + .58f * sin(phase))
                val sweep = Brush.verticalGradient(listOf(Color.Transparent, ice.copy(.36f * bass),
                    Color.Transparent), at - h * .35f, at + h * .35f)
                drawPath(facets, sweep)
                drawPath(mesh, sweep, style = Stroke(2.dp.toPx()))
            }
            wave.reset()
            bars.reset()
            val count = spectrum.bands * 4
            for (i in 0..count) {
                val x = w * i / count
                val band = minOf(i, count - i) / 2
                val level = spectrum.level(band.coerceAtMost(spectrum.bands - 1))
                val carrier = sin(i * .13f + phase * 6) + .48f * sin(i * 2.1f - phase * 24)
                val y = h * (.5f + level * .072f * carrier)
                if (i == 0) wave.moveTo(x, y) else wave.lineTo(x, y)
                bars.moveTo(x, h)
                bars.lineTo(x, h * (1f - level * .29f))
            }
            drawPath(bars, Color(0x36b5d2fa), style = Stroke(w / count * .44f))
            drawPath(wave, Color(0x68e4faff), style = Stroke(1.dp.toPx()))
        }
    })
}
