package io.github.gaboron.amllspw.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput

internal const val FLOW_TRAIL_SEGMENTS = 4

/** Keep a bounded, independently fading ribbon along the recent mouse path. */
internal class ArtworkFlowPointer {
    private class Segment {
        var from = Offset.Zero
        var to = Offset.Zero
        var strength = 0f
        var age = 0f
        var endDistance = 0.0
    }

    private val segments = Array(FLOW_TRAIL_SEGMENTS) { Segment() }
    private var head = 0
    private var strokeOpen = false
    private var activeCount = 0
    private var traveled = 0.0

    fun move(from: Offset, to: Offset) {
        val delta = to - from
        val distance = delta.getDistance()
        if (distance < .0001f) return
        val current = segments[head]
        val path = current.to - current.from
        val length = path.getDistance()
        // Merge nearby samples on the same heading so dense input doesn't churn the ribbon.
        val extend = strokeOpen && current.strength > 0f && current.to == from && length < .12f &&
            path.x * delta.x + path.y * delta.y > .82f * length * distance
        val segment = if (extend) current else {
            head = (head + 1) % segments.size
            strokeOpen = true
            segments[head].also {
                if (it.strength == 0f) activeCount++
                it.from = from
                it.strength = .22f
            }
        }
        segment.to = to
        segment.age = 0f
        segment.strength = (segment.strength + distance * 9f).coerceAtMost(1f)
        traveled += distance
        segment.endDistance = traveled
    }

    fun endStroke() {
        strokeOpen = false
    }

    fun advance(seconds: Float) {
        if (activeCount == 0) return
        for (segment in segments) {
            if (segment.strength == 0f) continue
            segment.age += seconds
            if (segment.age >= 1.55f) {
                segment.strength = 0f
                activeCount--
            }
        }
    }

    fun writeTrail(paths: FloatArray, shape: FloatArray, bounds: FloatArray): Boolean {
        if (activeCount == 0) return false
        bounds[0] = Float.POSITIVE_INFINITY
        bounds[1] = Float.POSITIVE_INFINITY
        bounds[2] = Float.NEGATIVE_INFINITY
        bounds[3] = Float.NEGATIVE_INFINITY
        bounds[4] = 0f
        for (index in segments.indices) {
            val segment = segments[index]
            val at = index * 4
            if (segment.strength == 0f) {
                shape[at + 1] = 0f
                continue
            }
            val path = segment.to - segment.from
            val length = path.getDistance()
            val direction = path / length
            val behindTip = (traveled - segment.endDistance).toFloat().coerceAtLeast(0f)
            // A fresh stroke opens from its narrow tip. The whole wake diffuses as it ages.
            val diffusion = .28f * ramp(segment.age / .85f)
            fun width(distance: Float) = .15f + .55f * ramp(distance / .22f) + diffusion
            val tailWidth = width(behindTip + length)
            val tipWidth = width(behindTip)
            paths[at] = segment.from.x
            paths[at + 1] = segment.from.y
            paths[at + 2] = direction.x
            paths[at + 3] = direction.y
            shape[at] = length
            shape[at + 1] = segment.strength * (1f - ramp((segment.age - .06f) / 1.49f))
            shape[at + 2] = tailWidth
            shape[at + 3] = (tipWidth - tailWidth) / length
            bounds[0] = minOf(bounds[0], segment.from.x, segment.to.x)
            bounds[1] = minOf(bounds[1], segment.from.y, segment.to.y)
            bounds[2] = maxOf(bounds[2], segment.from.x, segment.to.x)
            bounds[3] = maxOf(bounds[3], segment.from.y, segment.to.y)
            bounds[4] = maxOf(bounds[4], tailWidth)
        }
        return true
    }

    private fun ramp(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

internal fun Modifier.trackArtworkFlowPointer(pointer: ArtworkFlowPointer): Modifier = pointerInput(pointer) {
    awaitPointerEventScope {
        var previous: Offset? = null
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val mouse = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
            when (event.type) {
                PointerEventType.Enter -> previous = mouse.position
                PointerEventType.Exit -> {
                    previous = null
                    pointer.endStroke()
                }
                PointerEventType.Move -> {
                    val before = previous
                    val extent = maxOf(size.width, size.height).toFloat()
                    if (before != null && before != mouse.position && extent > 0f) {
                        val origin = Offset(size.width * .5f, size.height * .5f)
                        pointer.move((before - origin) / extent, (mouse.position - origin) / extent)
                    }
                    previous = mouse.position
                }
            }
        }
    }
}
