package io.github.gaboron.amllspw.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.exp

/** Accumulate mouse movement between frames and let the local displacement fade with time. */
internal class ArtworkFlowPointer {
    var center = Offset.Zero
        private set
    var displacement = Offset.Zero
        private set
    private var target = Offset.Zero
    private var movement = Offset.Zero

    fun move(position: Offset, delta: Offset) {
        target = position
        movement += delta
    }

    fun advance(seconds: Float) {
        if (displacement == Offset.Zero && movement == Offset.Zero) return
        val follow = 1f - exp(-seconds / .045f)
        center = if (displacement == Offset.Zero) target else center + (target - center) * follow
        val push = displacement * exp(-seconds / .32f) + movement * 1.6f
        movement = Offset.Zero
        val length = push.getDistance()
        displacement = when {
            length < .0002f -> Offset.Zero
            length > .095f -> push * (.095f / length)
            else -> push
        }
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
                PointerEventType.Exit -> previous = null
                PointerEventType.Move -> {
                    val before = previous
                    val extent = maxOf(size.width, size.height).toFloat()
                    if (before != null && before != mouse.position && extent > 0f) {
                        val origin = Offset(size.width * .5f, size.height * .5f)
                        pointer.move((mouse.position - origin) / extent, (mouse.position - before) / extent)
                    }
                    previous = mouse.position
                }
            }
        }
    }
}
