package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.delay
import java.awt.Point
import java.awt.Toolkit
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage

private const val PointerIdleMillis = 3_000L
internal val LocalPlayerIdlePointerIcon = compositionLocalOf<PointerIcon?> { null }

private val invisiblePlayerPointer by lazy {
    runCatching {
        val toolkit = Toolkit.getDefaultToolkit()
        val size = toolkit.getBestCursorSize(16, 16)
        if (size.width == 0 || size.height == 0) null else PointerIcon(toolkit.createCustomCursor(
            BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB), Point(), "Player idle",
        ))
    }.getOrNull()
}

internal class PlayerPointerIdle(nowNanos: Long = System.nanoTime()) {
    var idleSince by mutableStateOf<Long?>(nowNanos)
        private set
    var hidden by mutableStateOf(false)
        private set
    private var location: Offset? = null
    private var held = false

    val icon: PointerIcon? get() = if (hidden) invisiblePlayerPointer else null

    fun update(position: Offset, pressed: Boolean, scrolled: Boolean, nowNanos: Long = System.nanoTime()) {
        if (position == location && pressed == held && !scrolled) return
        location = position
        held = pressed
        hidden = false
        idleSince = if (pressed) null else nowNanos
    }

    fun leave() {
        location = null
        held = false
        hidden = false
        idleSince = null
    }

    fun expire(since: Long) {
        if (idleSince == since) hidden = true
    }
}

@Composable
internal fun rememberPlayerPointerIdle(enabled: Boolean): PlayerPointerIdle? {
    if (!enabled || !LocalWindowInfo.current.isWindowFocused) return null
    val idle = remember { PlayerPointerIdle() }
    val since = idle.idleSince
    // The timer never cancels an in-flight pointer await. The input node stays ready
    // to receive the very first mouse event after the cursor disappears.
    LaunchedEffect(idle, since) {
        if (since != null) {
            val elapsed = (System.nanoTime() - since) / 1_000_000L
            delay((PointerIdleMillis - elapsed).coerceAtLeast(0L))
            idle.expire(since)
        }
    }
    return idle
}

internal fun Modifier.trackPlayerPointer(idle: PlayerPointerIdle): Modifier = pointerInput(idle) {
    awaitPointerEventScope {
        var hasNativePosition = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val mouse = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
            if (event.type == PointerEventType.Exit) {
                idle.leave()
                continue
            }
            val native = event.nativeEvent as? MouseEvent
            val position = if (native != null) {
                hasNativePosition = true
                Offset(native.xOnScreen.toFloat(), native.yOnScreen.toFloat())
            } else {
                // Layout-driven hover events must not count as desktop mouse motion.
                if (hasNativePosition) continue
                mouse.position
            }
            idle.update(position, mouse.pressed, event.type == PointerEventType.Scroll)
        }
    }
}
