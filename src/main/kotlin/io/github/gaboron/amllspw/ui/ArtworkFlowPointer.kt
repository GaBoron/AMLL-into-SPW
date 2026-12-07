package io.github.gaboron.amllspw.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.exp

internal const val FLOW_TRAIL_SEGMENTS = 4

/** Keep a bounded, independently fading ribbon along the recent mouse path. */
internal class ArtworkFlowPointer {
    private class Segment {
        var from = Offset.Zero
        var to = Offset.Zero
        var strength = 0f
    }

    private val segments = Array(FLOW_TRAIL_SEGMENTS) { Segment() }
    private var head = 0
    private var strokeOpen = false
    private var activeCount = 0

    fun move(from: Offset, to: Offset) {
        val delta = to - from
        val distance = delta.getDistance()
        if (distance < .0001f) return
        val current = segments[head]
        val path = current.to - current.from
        val length = path.getDistance()
        // Merge nearby samples on the same heading so dense input doesn't churn the ribbon.
        val extend = strokeOpen && current.strength > 0f && current.to == from && length < .09f &&
            path.x * delta.x + path.y * delta.y > .82f * length * distance
        val segment = if (extend) current else {
            head = (head + 1) % segments.size
            strokeOpen = true
            segments[head].also {
                if (it.strength == 0f) activeCount++
                it.from = from
                it.strength = 0f
            }
        }
        segment.to = to
        segment.strength = (segment.strength + distance * 11f).coerceAtMost(1f)
    }

    fun endStroke() {
        strokeOpen = false
    }

    fun advance(seconds: Float) {
        if (activeCount == 0) return
        val decay = exp(-seconds / .40f)
        for (segment in segments) {
            if (segment.strength == 0f) continue
            segment.strength *= decay
            if (segment.strength < .004f) {
                segment.strength = 0f
                activeCount--
            }
        }
    }

    fun writeTrail(paths: FloatArray, lengths: FloatArray, strengths: FloatArray, bounds: FloatArray): Boolean {
        if (activeCount == 0) return false
        bounds[0] = Float.POSITIVE_INFINITY
        bounds[1] = Float.POSITIVE_INFINITY
        bounds[2] = Float.NEGATIVE_INFINITY
        bounds[3] = Float.NEGATIVE_INFINITY
        for (index in segments.indices) {
            val segment = segments[index]
            strengths[index] = segment.strength
            if (segment.strength == 0f) continue
            val path = segment.to - segment.from
            val length = path.getDistance()
            val direction = path / length
            val at = index * 4
            paths[at] = segment.from.x
            paths[at + 1] = segment.from.y
            paths[at + 2] = direction.x
            paths[at + 3] = direction.y
            lengths[index] = length
            bounds[0] = minOf(bounds[0], segment.from.x, segment.to.x)
            bounds[1] = minOf(bounds[1], segment.from.y, segment.to.y)
            bounds[2] = maxOf(bounds[2], segment.from.x, segment.to.x)
            bounds[3] = maxOf(bounds[3], segment.from.y, segment.to.y)
        }
        return true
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
