package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.drawText

/** A large outlined impression of the singing glyph, behind the sharp moving face. */
internal fun DrawScope.paintLetterEcho(row: LineLayout, flight: OrbitLetters.Flight, screen: Rect, alpha: Float,
    ink: Color, palette: List<Int>) {
    val front = flight.echo ?: return
    val back = flight.tail
    val a = front.intensity * front.intensity
    val b = back?.let { it.intensity * it.intensity } ?: 0f
    val progress = (front.rect.center.x * a + (back?.rect?.center?.x ?: 0f) * b) /
        ((a + b) * row.main.size.width.coerceAtLeast(1))
    val tint = palette.getOrNull(row.documentIndex % palette.size.coerceAtLeast(1))?.let(::Color) ?: ink
    val accent = lerp(tint, ink, .36f)
    val center = Offset(size.width * (.32f + .36f * progress), screen.center.y - row.emPx * .6f)
    val radius = minOf(size.width * .44f, row.emPx * 5.5f)
    val light = Brush.radialGradient(listOf(accent.copy(alpha = .32f), tint.copy(alpha = .13f),
        tint.copy(alpha = 0f)), center, radius)
    val strength = if (ink.luminance() < .35f) .38f else 1f
    drawCircle(light, radius, center, alpha = alpha * minOf(1f, a + b) * strength)
    fun outline(echo: OrbitLetters.Echo, weight: Float) {
        val rect = echo.rect
        val amount = alpha * weight / maxOf(1f, a + b)
        val scale = minOf(size.width * .58f / row.emPx, 7f) * (.92f + .16f * echo.drift)
        val projection = projectedPlane(rect.center, -.38f + .48f * echo.drift, .1f, -.16f, scale, row.emPx * 3f)
        projection.place(center.x, center.y)
        withTransform({ transform(projection) }) {
            clipRect(rect.left, rect.top, rect.right, rect.bottom) {
                drawText(row.main, color = ink, alpha = .15f * amount, drawStyle = Stroke(row.emPx * .004f))
            }
        }
    }
    if (back != null) outline(back, b)
    outline(front, a)
}
