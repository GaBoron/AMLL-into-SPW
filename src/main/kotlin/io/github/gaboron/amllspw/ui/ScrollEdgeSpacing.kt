package io.github.gaboron.amllspw.ui

import kotlin.math.exp

internal fun scrollEdgeMomentum(previous: Float, delta: Float, dt: Float, rowHeight: Float, scrolling: Boolean): Float {
    if (dt <= 0f || rowHeight <= 0f) return previous
    val target = if (scrolling) (delta / (dt * rowHeight * 17f)).coerceIn(-1f, 1f) else 0f
    val response = if (scrolling) .045f else .075f
    return previous + (target - previous) * (1f - exp(-dt / response))
}

/** Pull the middle forward, with compressed spacing at the exit and stretched spacing at the entrance. */
internal fun scrollEdgeOffset(position: Float, viewport: Float, rowHeight: Float, momentum: Float): Float {
    val edge = minOf(viewport * .45f, rowHeight * 2.5f)
    if (edge <= 0f || momentum == 0f) return 0f
    val fromExit = if (momentum > 0f) position else viewport - position
    val exit = (1f - fromExit / edge).coerceIn(0f, 1f)
    val entrance = (1f - (viewport - fromExit) / edge).coerceIn(0f, 1f)
    return momentum * edge * (.15f * exit * exit + .26f * entrance * entrance - .175f)
}
