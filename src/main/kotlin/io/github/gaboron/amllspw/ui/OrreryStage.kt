package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

internal val starGold = Color(0xffffd78c)
private val verdigris = Color(0xff79e3d4)
private val enamel = Color(0xff092530)

internal fun DrawScope.drawStar(at: Offset, radius: Float, tint: Color) {
    val path = Path().apply {
        moveTo(at.x, at.y - radius)
        quadraticTo(at.x + radius * .1f, at.y - radius * .1f, at.x + radius, at.y)
        quadraticTo(at.x + radius * .1f, at.y + radius * .1f, at.x, at.y + radius)
        quadraticTo(at.x - radius * .1f, at.y + radius * .1f, at.x - radius, at.y)
        quadraticTo(at.x - radius * .1f, at.y - radius * .1f, at.x, at.y - radius)
        close()
    }
    drawPath(path, tint)
}

@Composable
internal fun OrreryBackdrop() {
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val pole = Offset(size.width * .28f, size.height * .34f)
        val unit = size.minDimension
        drawRect(Brush.radialGradient(listOf(Color(0xff15535b), Color(0xff072433), Color(0xff020d1e)),
            pole, size.maxDimension * .8f))
        repeat(8) {
            drawCircle(Color(0x188be0cc), unit * (.4f + it * .087f), pole, style = Stroke(1f))
        }
        val random = Random(121)
        repeat(220) { i ->
            val point = Offset(random.nextFloat() * size.width, random.nextFloat() * size.height)
            val tint = (if (i % 3 == 0) starGold else Color.White).copy(alpha = random.nextFloat() * .48f + .1f)
            if (i % 16 == 0) drawStar(point, unit * .009f, tint)
            else drawCircle(tint, .5f + random.nextFloat() * unit * .0016f, point)
        }
        repeat(7) {
            var point = Offset(random.nextFloat() * size.width, random.nextFloat() * size.height)
            repeat(5) {
                val next = point + Offset(unit * (.04f + random.nextFloat() * .08f), unit * (random.nextFloat() - .5f) * .2f)
                drawLine(Color(0x308de0df), point, next, 1f)
                drawCircle(Color(0x958de0df), unit * .0028f, next)
                point = next
            }
        }
    }
}

private fun polar(radius: Float, angle: Float) =
    stageCenter + Offset(sin(angle) * radius, -cos(angle) * radius)

internal fun DrawScope.drawOrrery(art: ImageBitmap?, ms: Long) {
    val minute = ms.mod(60000) / 60000f
    val hour = ms.mod(3600000) / 3600000f
    val brass = Brush.linearGradient(listOf(Color(0xffa86e47), Color(0xffffe6aa), Color(0xff936944),
        Color(0xffffe8b2)), Offset(0f, 0f), Offset(920f, 630f))
    drawCircle(Color(0x66000a12), 476f, Offset(500f, 519f))
    drawCircle(enamel, 477f, stageCenter)
    drawCircle(brass, 476f, stageCenter, style = Stroke(8f))
    drawCircle(brass, 460f, stageCenter, style = Stroke(2f))
    repeat(120) { i ->
        val angle = i * .05235988f
        val major = i % 10 == 0
        drawLine(if (major) starGold else Color(0x99a1c4bc), polar(456f, angle),
            polar(if (major) 427f else if (i % 2 == 0) 438f else 446f, angle), if (major) 6f else 2f)
        if (major) drawStar(polar(408f, angle), if (i % 30 == 0) 21f else 10f, starGold)
    }
    drawCircle(Color(0xff2d6364), 377f, stageCenter, style = Stroke(3f))
    drawArc(verdigris, minute * 360f - 155f, 65f, false, Offset(123f, 123f), Size(754f, 754f), style = Stroke(5f))
    drawCircle(brass, 343f, stageCenter, style = Stroke(3f))
    rotate(-26f, stageCenter) {
        drawOval(brass, Offset(-12f, 314f), Size(1024f, 372f), style = Stroke(3f))
        drawOval(brass, Offset(314f, -12f), Size(372f, 1024f), style = Stroke(3f))
    }
    val sun = polar(377f, minute * 6.2831855f)
    drawCircle(Brush.radialGradient(listOf(verdigris, Color.Transparent), sun, 62f), 62f, sun)
    drawStar(sun, 42f, Color.White)
    val moon = polar(343f, hour * 6.2831855f + 4.46f)
    drawCircle(starGold, 26f, moon)
    drawCircle(enamel, 22f, moon + Offset(9f, -7f))
    drawCircle(brass, 301f, stageCenter)
    drawCircle(enamel, 293f, stageCenter)
    clipPath(Path().apply { addOval(Rect(stageCenter, 284f)) }) { drawJacket(art, 216, 216, 568) }
    drawCircle(brass, 284f, stageCenter, style = Stroke(3f))
}
