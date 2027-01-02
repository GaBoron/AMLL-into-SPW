package io.github.gaboron.amllspw.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.github.gaboron.amllspw.cover.blurredCoverArtwork
import kotlin.math.cos
import kotlin.math.roundToInt

internal val peachCream = Color(0xffffebca)
internal val peachCoral = Color(0xffe76953)
private val melon = Color(0xffefc3a6)

@Composable
internal fun PeachBackdrop(art: ImageBitmap?, spectrum: PlayerSpectrumMotion?,
    fade: FiniteAnimationSpec<Float>, position: () -> Long) {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(peachCream)
        drawPetals(position())
    }
    val dots = remember { halftone() }
    val prepared = produceState<ImageBitmap?>(null, art) {
        value = art?.let { withContext(Dispatchers.Default) { blurredCoverArtwork(it, enhanced = true) } }
    }.value
    Crossfade(prepared, Modifier.fillMaxSize(), animationSpec = fade) { blur ->
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val left = w * .372f
            val radius = h * .93f
            val arc = Path().apply {
                addOval(Rect(Offset(left + radius, h / 2), radius))
                addRect(Rect(left + radius, 0f, maxOf(w, left + radius), h))
                fillType = PathFillType.NonZero
            }
            clipPath(arc) {
                drawRect(Brush.linearGradient(listOf(melon, Color(0xff9082a0), Color(0xffffb0a0))))
                if (blur != null) {
                    val side = (maxOf(w - left, h) * 1.57f).roundToInt()
                    drawImage(blur, dstOffset = IntOffset(((w + left - side) / 2).roundToInt(), ((h - side) / 2).roundToInt()),
                        dstSize = IntSize(side, side), filterQuality = FilterQuality.Low)
                }
                drawRect(peachCream.copy(.22f))
                drawImage(dots, dstOffset = IntOffset(left.toInt(), 0),
                    dstSize = IntSize((w - left).roundToInt(), h.roundToInt()))
            }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        if (spectrum != null) drawBands(spectrum)
        if (size.height > size.width) drawRect(peachCream.copy(.74f))
    }
}

// Stagger the changes across cells so the pattern keeps its grid while petals trade corners.
private fun DrawScope.drawPetals(ms: Long) {
    val step = size.height * .203f
    if (step <= 0f) return
    val tile = Size(step * 2, step * 2)
    for (row in 0..4) for (col in 0..(size.width * .5f / step + 1).toInt()) {
        val x = step * (col - .5f)
        val y = step * row
        val seed = col * 37 + row * 83
        val phase = (ms + seed * 31L).mod(6400L) / 3200f
        val mix = (.5f - .5f * cos(phase * Math.PI).toFloat())
        val color = if ((col + row) % 2 == 0) melon else Color(0xfff6d4b6)
        repeat(2) { i ->
            val corner = (seed + i) % 4
            val dx = if (corner == 1 || corner == 2) 0f else step
            val dy = if (corner >= 2) 0f else step
            drawArc(color, corner * 90f, 90f, true, Offset(x - dx, y - dy), tile,
                alpha = if (i == 0) 1f - mix else mix)
        }
    }
}

// Generate the print screen once, independent of playback frames and window size.
private fun halftone(): ImageBitmap {
    val bitmap = ImageBitmap(800, 720)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(800f, 720f)) {
        for (y in 0..144) for (x in 0..160) {
            val point = Offset(x * 5f, y * 5f)
            val distance = (point - Offset(220f, 335f)).getDistance()
            val weight = (distance / 530f).coerceIn(.14f, 1f)
            val light = (x + y) % 2 == 0
            val ink = if (light) Color.White else Color(0xff382139)
            drawCircle(ink.copy(weight * if (light) .48f else .35f), 1.35f + weight * 1.25f, point)
        }
    }
    return bitmap
}

private fun DrawScope.drawBands(spectrum: PlayerSpectrumMotion) {
    val pitch = size.height / 64
    repeat(64) { index ->
        val band = index * (spectrum.bands - 1) / 63f
        val low = band.toInt()
        val high = minOf(low + 1, spectrum.bands - 1)
        val level = spectrum.level(low) + (spectrum.level(high) - spectrum.level(low)) * (band - low)
        val width = size.width * .51f * level.coerceIn(0f, 1f)
        if (width > 0f) {
            val y = size.height - (index + .5f) * pitch
            drawLine(Color.White.copy(.56f), Offset(size.width - width, y), Offset(size.width, y),
                pitch * .48f, StrokeCap.Round)
        }
    }
}

private val peachCoverClip by lazy { Path().apply { addOval(Rect(stageCenter, 467f)) } }

internal fun DrawScope.drawPeachCover(art: ImageBitmap?) {
    drawCircle(peachCream, 500f, stageCenter)
    clipPath(peachCoverClip) {
        drawJacket(art, 33, 33, 934)
    }
}
