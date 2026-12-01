package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage

private const val PointerIdleMillis = 3_000L

private val invisiblePlayerPointer by lazy {
    runCatching {
        val toolkit = Toolkit.getDefaultToolkit()
        val size = toolkit.getBestCursorSize(16, 16)
        if (size.width == 0 || size.height == 0) null else PointerIcon(toolkit.createCustomCursor(
            BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB), Point(), "Player idle",
        ))
    }.getOrNull()
}

@Composable
internal fun playerIdlePointer(enabled: Boolean): Modifier {
    if (!enabled || !LocalWindowInfo.current.isWindowFocused) return Modifier
    var hidden by remember { mutableStateOf(false) }
    val icon = if (hidden) invisiblePlayerPointer else null
    return Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            var hovering = true
            var held = false
            var lastActivity = System.nanoTime()
            while (true) {
                val event = if (hovering && !held && !hidden) {
                    val idle = (System.nanoTime() - lastActivity) / 1_000_000L
                    withTimeoutOrNull((PointerIdleMillis - idle).coerceAtLeast(1L)) {
                        awaitPointerEvent(PointerEventPass.Initial)
                    }
                } else awaitPointerEvent(PointerEventPass.Initial)
                if (event == null) {
                    hidden = true
                    continue
                }
                val mouse = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
                val activity = event.type != PointerEventType.Move || mouse.position != mouse.previousPosition
                if (activity) {
                    hidden = false
                    lastActivity = System.nanoTime()
                }
                hovering = event.type != PointerEventType.Exit
                held = mouse.pressed
            }
        }
    }.pointerHoverIcon(icon ?: PointerIcon.Default, overrideDescendants = icon != null)
}
