package io.github.gaboron.amllspw.timeline

internal class ActivationEnvelope(initial: Float = 0f, enterSeconds: Float = .3f, exitSeconds: Float = .45f,
    easing: CubicBezier? = null) {
    private val state = floatArrayOf(initial, initial, initial, 0f, enterSeconds, exitSeconds,
        if (easing == null) 0f else 1f, easing?.x1 ?: 0f, easing?.y1 ?: 0f, easing?.x2 ?: 0f, easing?.y2 ?: 0f)
    val value get() = state[0]

    fun update(active: Boolean, dt: Float, snap: Boolean = false): Float {
        if (state[1] != value || value != (if (active) 1f else 0f)) NativeTime.envelope(state, active, dt, snap)
        return value
    }
}
