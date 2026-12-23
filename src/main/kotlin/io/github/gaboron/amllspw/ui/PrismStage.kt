package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal val prismIce = Color(0xff89faff)
private val blue = Color(0xff388aff)
private const val RADIUS = 383f
private val label = Path().apply { addOval(Rect(stageCenter, RADIUS)) }

internal fun DrawScope.drawPrismLabel(art: ImageBitmap?) {
    if (art == null) return
    clipPath(label) { drawJacket(art, 117, 117, 766) }
}

@Composable
internal fun PrismBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        if (size.isEmpty()) return@Canvas
        drawRect(Brush.verticalGradient(listOf(Color(0xff0e0e1b), Color(0xff202440))))
        drawRect(Brush.radialGradient(listOf(Color(0x483969cb), Color.Transparent),
            Offset(center.x, size.height), size.height * .76f))
    }
}

// The jacket and the mesh share a scale. Draw the inner peaks over the live cover,
// outside its crossfade, so a track change never doubles or fades the spectrum.
internal fun Modifier.prismRing(spectrum: PlayerSpectrumMotion?, position: () -> Long) = drawWithCache {
    val mesh = PrismMesh(spectrum?.bands ?: 48)
    onDrawWithContent {
        val pulse = spectrum?.bassExpansion() ?: 0f
        val zoom = 1f + .032f * pulse
        val unit = size.minDimension / 1000f * zoom
        if (unit <= 0f) return@onDrawWithContent
        withTransform({
            translate(center.x, center.y)
            scale(unit, unit, Offset.Zero)
        }) { drawCircle(mesh.halo, 720f, Offset.Zero) }
        scale(zoom, zoom, center) { this@onDrawWithContent.drawContent() }
        withTransform({
            translate(center.x, center.y)
            scale(unit, unit, Offset.Zero)
        }) {
            mesh.paint(this, spectrum, position(), pulse)
        }
    }
}

private fun direction(angle: Double) = Offset(cos(angle).toFloat(), sin(angle).toFloat())

private fun Path.vertex(point: Offset, start: Boolean = false) {
    if (start) moveTo(point.x, point.y) else lineTo(point.x, point.y)
}

/** Mirror each band across the horizontal diameter, placing the bass peaks on the left. */
private class PrismMesh(private val bands: Int) {
    private val spokes = Array(bands * 2) { direction(PI * ((it + .5) / bands + 1)) }
    private val outer = Path()
    private val inner = Path()
    private val ribs = Path()
    private val ribbon = Path()
    private val ray = Path()
    val halo = Brush.radialGradient(
        0f to Color(0xff192354), .34f to Color(0xff274693), .49f to Color(0xff2961bc),
        .535f to Color(0xff48a6e1), .59f to Color(0xc83577dc), .76f to Color(0x502656b9),
        1f to Color.Transparent, center = Offset.Zero, radius = 720f)
    private val light = Brush.radialGradient(
        0f to Color.Transparent, .5f to Color(0xff86daff), 1f to Color.Transparent,
        center = Offset.Zero, radius = 780f)

    fun paint(scope: DrawScope, spectrum: PlayerSpectrumMotion?, ms: Long, beat: Float) = with(scope) {
        outer.reset()
        inner.reset()
        ribs.reset()
        for (i in spokes.indices) {
            val band = minOf(i, spokes.lastIndex - i)
            val level = spectrum?.level(band) ?: 0f
            val peak = level * level
            val axis = spokes[i]
            val high = axis * (RADIUS + 6f + 102f * peak)
            val low = axis * (RADIUS - 6f - 90f * peak)
            outer.vertex(high, i == 0)
            inner.vertex(low, i == 0)
            ribs.vertex(low, true)
            ribs.vertex(high)

            // Taper the light shafts independently of the mesh to break up the silhouette.
            val tangent = Offset(-axis.y, axis.x)
            val width = 7f + i * 17 % 29
            val depth = 465f + i * 79 % 260 + 50f * level
            ray.reset()
            ray.vertex(axis * (90f + i * 61 % 215), true)
            ray.vertex(axis * depth + tangent * width)
            ray.vertex(axis * (depth + 18f) - tangent * width)
            ray.close()
            drawPath(ray, light, alpha = .025f + .012f * (i % 6) + .18f * peak)
        }
        outer.close()
        inner.close()
        drawShards(ms, beat)
        ribbon.reset()
        ribbon.fillType = PathFillType.EvenOdd
        ribbon.addPath(outer)
        ribbon.addPath(inner)
        drawPath(ribbon, Color(0x984594dc))
        for (edge in listOf(ribbon, ribs)) {
            drawPath(edge, blue, alpha = .14f, style = Stroke(32f, join = StrokeJoin.Round))
            drawPath(edge, prismIce, alpha = .19f, style = Stroke(11f, join = StrokeJoin.Round))
            drawPath(edge, prismIce, alpha = if (edge === ribs) .74f else 1f,
                style = Stroke(if (edge === ribs) 2.4f else 3.6f, join = StrokeJoin.Round))
        }
    }

    private fun DrawScope.drawShards(ms: Long, beat: Float) {
        val seconds = ms / 1000.0
        repeat(68) { i ->
            val phase = ((seconds / (6 + i % 7) + i * .618034) % 1).toFloat()
            val opacity = sin(PI * phase).toFloat() * (.18f + .11f * (i % 5))
            val axis = direction(i * 2.4 + phase * .14)
            val origin = axis * (394f + 308f * phase + 22f * beat)
            val span = 5f + i * 13 % 29
            val tip = direction(i * 1.72 + phase * 3.5) * span
            val side = Offset(-tip.y, tip.x) * (.22f + .14f * (i % 5))
            ray.reset()
            ray.vertex(origin + tip, true)
            ray.vertex(origin - tip + side)
            ray.vertex(origin - tip * .48f - side)
            ray.close()
            drawPath(ray, blue, alpha = opacity * .25f)
            drawPath(ray, prismIce, alpha = opacity, style = Stroke(2.6f))
        }
    }
}
