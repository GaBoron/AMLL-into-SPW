package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

internal class PlayerQueueOverscroll(
    private val scope: CoroutineScope, private val limit: Float, private val enabled: () -> Boolean,
) : NestedScrollConnection {
    var offset by mutableFloatStateOf(0f)
        private set

    private var touchHeld = false
    private var rebound: Job? = null

    fun touch(held: Boolean) {
        if (touchHeld == held) return
        touchHeld = held
        if (held) rebound?.cancel() else returnToEdge()
    }

    fun wheelAtEdge(pixels: Float): Boolean {
        if (!enabled()) return false
        stretch(pixels - unwind(pixels))
        return true
    }

    fun reset() {
        rebound?.cancel()
        offset = 0f
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (enabled() && source == NestedScrollSource.UserInput) Offset(0f, unwind(available.y)) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (!enabled() || source != NestedScrollSource.UserInput || abs(available.y) < .5f) return Offset.Zero
        stretch(available.y)
        return Offset(0f, available.y)
    }

    private fun unwind(pixels: Float): Float {
        if (pixels * offset >= 0f) return 0f
        val consumed = sign(pixels) * minOf(abs(pixels), abs(offset))
        offset += consumed
        if (!touchHeld) returnToEdge(100L)
        return consumed
    }

    private fun stretch(pixels: Float) {
        if (pixels == 0f) return
        // Equal increments consume a decreasing share of the remaining stretch.
        offset += sign(pixels) * (limit - abs(offset)) * (1f - exp(-abs(pixels) * .7f / limit))
        if (!touchHeld) returnToEdge(100L)
    }

    private fun returnToEdge(waitMillis: Long = 0L) {
        rebound?.cancel()
        if (offset == 0f) return
        rebound = scope.launch {
            delay(waitMillis)
            animate(offset, 0f, animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessLow,
                visibilityThreshold = .15f)) { value, _ -> offset = value }
            offset = 0f
        }
    }
}
