package io.github.gaboron.amllspw.timeline

/** Two floats travel as a single primitive result. Preview never mutates the display state. */
internal class SpringMotion(var value: Float = 0f, private var stiffness: Float = 125f, private var damping: Float = 19f) {
    var velocity = 0f
        private set
    fun configure(stiffness: Float, damping: Float) {
        this.stiffness = stiffness
        this.damping = damping
    }
    fun snap(target: Float) = transfer(target, 0f)
    fun transfer(position: Float, speed: Float) {
        value = position
        velocity = speed
    }
    private fun step(mode: Int, target: Float, seconds: Float, prior: Float = target, delay: Float = 0f): Float {
        // Match the native resting state exactly. A delayed preview can still move via prior.
        if ((mode == 0 || mode == 2) && value == target && velocity == 0f) return value
        val bits = NativeTime.spring(mode, value, velocity, stiffness, damping, target, seconds, prior, delay)
        val x = Float.fromBits((bits ushr 32).toInt())
        if (mode != 1) transfer(x, Float.fromBits(bits.toInt()))
        return x
    }
    fun update(target: Float, deltaSeconds: Float) = step(0, target, deltaSeconds)
    fun preview(target: Float, seconds: Float, previousTarget: Float = target, delaySeconds: Float = 0f) =
        step(1, target, seconds, previousTarget, delaySeconds)
    fun updateBounded(target: Float, deltaSeconds: Float) = step(2, target, deltaSeconds)
    fun follow(target: Float, deltaSeconds: Float, responseSeconds: Float) = step(3, target, deltaSeconds, delay = responseSeconds)
}
