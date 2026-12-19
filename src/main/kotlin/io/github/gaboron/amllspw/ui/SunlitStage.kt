package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale

internal val sunlitGold = Color(0xffefbd27)
// A deeper shade of the vinyl stays legible on the pale background.
internal val sunlitLyric = Color(0xff995b00)

@Composable
internal fun SunlitBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.linearGradient(listOf(Color(0xffe8e8ec), Color(0xffdedee4))))
    }
}

/** The light and grooves stay still as the sleeve rotates. Keep them outside the video crossfade. */
internal fun Modifier.sunlitRecord() = drawBehind {
    val factor = size.minDimension / 1000f
    if (factor <= 0f) return@drawBehind
    scale(factor, factor, Offset.Zero) {
        val bounce = Offset(412f, 596f)
        drawCircle(Brush.radialGradient(.53f to Color(0xaaffd83c), .71f to Color(0x59ffdf67),
            1f to Color(0x00ffe88e), center = bounce, radius = 648f), 648f, bounce)
        val c = stageCenter
        drawCircle(Brush.radialGradient(
            .60f to Color(0xffdaa834), .65f to Color(0xffedc44a), .72f to Color(0xfff4d469),
            .94f to Color(0xfff1ce56), .98f to Color(0xfff9db77), 1f to Color(0xffd3ad48),
            center = c, radius = 500f), 500f, c)
        // Group the fine cuts into tracks, separated by a wider run-out groove.
        val count = (factor * 120f).toInt().coerceIn(8, 84)
        val step = 156f / count
        for (i in 0 until count) {
            val r = 327f + i * step
            val gap = i % (count / 4) == 0
            drawCircle(Color(0xff916215).copy(alpha = if (gap) .18f else .065f), r, c,
                style = Stroke(if (gap) 1.6f else 1f))
            drawCircle(Color(0x32fff7d3), r + step * .45f, c, style = Stroke(.9f))
        }
        val clear = Color(0x00fff9e6)
        drawCircle(Brush.sweepGradient(
            0f to clear, .08f to Color(0x44fff5c1), .18f to clear, .32f to Color(0x1da16a08),
            .39f to clear, .52f to Color(0x30fff7d6), .575f to Color(0x75fff8da),
            .63f to Color(0x46fff9e6), .74f to clear, .89f to Color(0x34bf8b12), 1f to clear,
            center = c), 499f, c)
        drawCircle(Color(0x83fff3b2), 495f, c, style = Stroke(2f))
        drawCircle(Color(0x46aa7108), 317f, c, style = Stroke(10f))
        drawCircle(Color(0x80fff4bd), 310f, c, style = Stroke(2f))
    }
}.clip(CircleShape)

private val sunlitLabel = Path().apply { addOval(Rect(stageCenter, 302f)) }

internal fun DrawScope.drawSunlitDisc(art: ImageBitmap?, ms: Long) {
    rotate((ms % 30_000L) * .012f, stageCenter) {
        clipPath(sunlitLabel) { drawJacket(art, 198, 198, 604) }
    }
    drawCircle(Color(0x55000000), 302f, stageCenter, style = Stroke(2f))
    drawCircle(Color(0x99ffecad), 10f, stageCenter)
    drawCircle(Color(0xff332816), 7f, stageCenter)
}
