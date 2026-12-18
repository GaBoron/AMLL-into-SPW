package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.*

private const val HOVER_IDLE_TIMEOUT_NANOS = 3_000_000_000L
private const val TIME_HINT_DELAY_NANOS = 1_000_000_000L

internal class LyricPointerState {
    var position by mutableStateOf<Offset?>(null)
        private set
    var pressed by mutableStateOf(false)
        private set

    private var lastPosition: Offset? = null
    private var lastActivityNanos = 0L
    private var mouse = false
    private var hoveredRow: Int? = null
    private var rowSince = 0L

    fun onPointerInput(position: Offset, pressed: Boolean, scrolled: Boolean = false,
        nowNanos: Long = System.nanoTime(), mouse: Boolean = true) {
        // Keep the physical position after expiry so repeated stationary events cannot
        // reactivate the highlight as lyrics move beneath the pointer.
        val active = position != lastPosition || pressed != this.pressed || scrolled || this.mouse != mouse
        lastPosition = position
        this.pressed = pressed
        this.mouse = mouse
        if (active) {
            hoveredRow = null
            this.position = position
            lastActivityNanos = nowNanos
        }
    }

    /** Track the same row across frames, including when playback moves lyrics under a still mouse. */
    fun timeHint(hits: List<ViewportMotion.Hit>, frameNanos: Long): ViewportMotion.Hit? {
        val point = position ?: return null
        if (!mouse || pressed) return null
        val hit = hits.firstOrNull { it.contains(point) && it.marker?.contains(point) != true }
        if (hit?.documentIndex != hoveredRow) {
            hoveredRow = hit?.documentIndex
            rowSince = frameNanos
        }
        return hit?.takeIf { frameNanos - rowSince >= TIME_HINT_DELAY_NANOS }
    }

    fun expireHover(nowNanos: Long = System.nanoTime()) {
        if (position != null && !pressed && nowNanos - lastActivityNanos >= HOVER_IDLE_TIMEOUT_NANOS) {
            position = null
        }
    }

    fun reset() {
        position = null
        pressed = false
        lastPosition = null
        hoveredRow = null
    }
}

internal fun Modifier.lyricHover(state: LyricPointerState): Modifier = pointerInput(state) {
    try {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Exit) {
                    state.reset()
                } else {
                    event.changes.firstOrNull()?.let {
                        if (it.type == PointerType.Touch && !it.pressed) state.reset()
                        else state.onPointerInput(it.position, it.pressed, event.type == PointerEventType.Scroll,
                            mouse = it.type == PointerType.Mouse)
                    }
                }
            }
        }
    } finally {
        state.reset()
    }
}

internal fun DrawScope.paintRowHover(bounds: Rect, alpha: Float, pressed: Boolean, emPx: Float, badApple: Boolean) {
    if (alpha <= .001f) return
    if (badApple) {
        drawRoundRect(Color.White, bounds.topLeft, bounds.size, CornerRadius(emPx * .25f),
            alpha = alpha.coerceIn(0f, 1f), style = Stroke(if (pressed) 2f * density else density))
        return
    }
    drawRoundRect(Color.White.copy(alpha = alpha.coerceIn(0f, 1f) * if (pressed) .02f else 1f / 15),
        bounds.topLeft, bounds.size, CornerRadius(emPx * .25f))
}
