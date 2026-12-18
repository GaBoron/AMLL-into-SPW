package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import io.github.gaboron.amllspw.timeline.ActivationEnvelope
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Keep projected ink, the HDR strip and pointer events on the same plane. */
internal class LyricProjection(val matrix: Matrix, private val source: Rect, private val raised: Rect?) {
    val bounds = matrix.map(source)
    val inkBounds = if (raised == null) bounds else matrix.map(source.copy(top = minOf(source.top, raised.top)))
    private val inverse = Matrix(matrix.values.copyOf()).apply { invert() }

    fun contains(point: Offset): Boolean {
        if (!inkBounds.contains(point)) return false
        val local = inverse.map(point)
        return source.contains(local) || raised?.contains(local) == true
    }
}

/** Each lyric travels around the same helix as its scroll spring approaches the camera. */
internal class LyricOrbit {
    private val browsing = ActivationEnvelope(0f, .22f, .42f)
    private var angle = .7f
    var strength = 1f
        private set
    private var focus = 0f
    private var width = 0f
    private var phase = angle

    fun update(size: Size, anchor: Float, dt: Float, playing: Boolean, manual: Boolean, reduced: Boolean) {
        width = size.width
        focus = size.height * anchor
        strength = 1f - .84f * browsing.update(manual, dt, reduced)
        if (playing && !reduced) angle = (angle + dt * .72f) % (2f * PI.toFloat())
        phase = if (reduced) .7f else angle
    }

    fun project(bounds: Rect, em: Float, highlight: Float, raised: Rect? = null): LyricProjection {
        val center = bounds.center
        // Depth follows the physical spring, never a discrete change of line index.
        val step = (center.y - focus) / maxOf(em * 2.5f, width * .19f, 1f)
        val depth = step * step / (1.1f + step * step) * (1f - highlight)
        val turn = phase + step * 1.28f
        // Ease very long paragraphs back to a plane so their ends stay readable while scrolling.
        val tilt = strength * minOf(1f, width * .55f / bounds.height.coerceAtLeast(1f))
        val yaw = (.50f * sin(phase) * (1f - depth) + 1.14f * sin(turn) * depth) * tilt
        val pitch = (.16f * cos(phase) - .94f * step / (1f + abs(step))) * tilt
        val roll = (-.06f + .13f * sin(phase * 2f) + .23f * depth * cos(turn)) *
            minOf(1f, 15f * em / width) * tilt
        val zoom = 1f + (.16f * highlight - .36f * depth) * tilt
        val slide = width * depth * .36f * cos(turn) * tilt
        val focal = maxOf(width * .91f, bounds.height * 1.5f, em * 7f, 1f)
        val m = projectedPlane(center, yaw, pitch, roll, zoom, focal)

        // Keep the near edge inside the lyric column even at maximum yaw.
        val local = m.map(bounds)
        val fit = minOf(1f, width / local.width.coerceAtLeast(1f))
        val travel = ((width - local.width * fit) * .5f).coerceAtLeast(0f)
        val x = center.x + slide.coerceIn(-travel, travel) - local.center.x * fit
        m.place(x, center.y, fit)
        return LyricProjection(m, bounds, raised)
    }
}

// Rotate local X/Y axes in 3D, then project onto a plane. The homogeneous divide is
// part of the matrix so the inverse also works for clicks anywhere inside a tilted row.
internal fun projectedPlane(pivot: Offset, yaw: Float, pitch: Float, roll: Float, zoom: Float, focal: Float): Matrix {
    val c = cos(roll)
    val s = sin(roll)
    return Matrix().apply {
        this[0, 0] = zoom * c * cos(yaw)
        this[0, 1] = zoom * s * cos(yaw)
        this[0, 3] = sin(yaw) / focal
        this[1, 0] = zoom * (c * sin(pitch) * sin(yaw) - s * cos(pitch))
        this[1, 1] = zoom * (s * sin(pitch) * sin(yaw) + c * cos(pitch))
        this[1, 3] = -sin(pitch) * cos(yaw) / focal
        translate(-pivot.x, -pivot.y)
    }
}

internal fun Matrix.place(x: Float, y: Float, scale: Float = 1f) {
    for (i in 0..3) {
        this[i, 0] = this[i, 0] * scale + x * this[i, 3]
        this[i, 1] = this[i, 1] * scale + y * this[i, 3]
    }
}
