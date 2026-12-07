package io.github.gaboron.amllspw.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput

internal fun Modifier.trackArtworkFlowPointer(pointer: ArtworkFlowFluid): Modifier = pointerInput(pointer) {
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
                        pointer.move((before - origin) / extent, (mouse.position - origin) / extent)
                    }
                    previous = mouse.position
                }
            }
        }
    }
}
