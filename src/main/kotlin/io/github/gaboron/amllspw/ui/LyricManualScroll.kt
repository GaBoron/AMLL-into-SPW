package io.github.gaboron.amllspw.ui

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

// Each outward increment takes the same fraction of the remaining room, even
// when a high-resolution wheel splits that increment across many events.
internal fun stretchEdge(offset: Float, pixels: Float, limit: Float): Float {
    if (limit <= 0f) return 0f
    return offset + sign(pixels) * (limit - abs(offset)) * (1f - exp(-abs(pixels) * .7f / limit))
}

internal class LyricManualScroll {
    private var min = 0f
    private var max = 0f
    private var limit = 0f
    private var position = 0f
    private var stretch = 0f
    private var releaseAt = 0L

    val target get() = position + stretch
    val atEdge get() = position == min || position == max

    fun bounds(lower: Float, upper: Float, travel: Float) {
        min = lower
        max = upper
        limit = travel
        position = position.coerceIn(min, max)
        stretch = if (atEdge) stretch.coerceIn(-limit, limit) else 0f
    }

    fun start(offset: Float) {
        position = offset.coerceIn(min, max)
        stretch = 0f
    }

    fun move(delta: Float) {
        // Only visible stretch needs to be unwound. Apply any remainder to
        // the lyrics immediately, even if both inputs arrive before a frame.
        var remaining = delta
        if (stretch * delta < 0f) {
            val consumed = sign(delta) * minOf(abs(delta), abs(stretch))
            stretch += consumed
            remaining -= consumed
        }
        val requested = position + remaining
        position = requested.coerceIn(min, max)
        stretch = stretchEdge(stretch, requested - position, limit)
    }

    fun advance(now: Long, input: Boolean, scrolling: Boolean) {
        // Keep a stationary drag stretched. Wheel bursts have no up event.
        // The existing row and footer springs animate the return together.
        if (input) releaseAt = now + 100_000_000L
        if (!scrolling && now >= releaseAt) stretch = 0f
    }
}
