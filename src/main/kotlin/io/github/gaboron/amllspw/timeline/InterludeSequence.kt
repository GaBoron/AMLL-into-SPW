package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.nativebridge.NativeCabinet

internal class InterludeSnapshot {
    var active = false
    var scale = 1f
    var opacity = 0f
    val dots = FloatArray(3)
    fun hide() { active = false; scale = 1f; opacity = 0f; dots.fill(0f) }
}

/** Host receives the six stamped fields and forwards them to the existing viewport. */
internal class InterludeSequence(private val remainingMs: Double, private val holdMs: Double) {
    val supported = remainingMs - holdMs - 1_000 >= 910

    fun sample(elapsedMs: Double, out: InterludeSnapshot) {
        val reply = NativeCabinet.receipt(28, 24) { double(remainingMs); double(holdMs); double(elapsedMs) }
        out.active = reply.getFloat() != 0f
        out.scale = reply.getFloat()
        out.opacity = reply.getFloat()
        for (i in out.dots.indices) out.dots[i] = reply.getFloat()
    }

    companion object {
        private val exitFade = CubicBezier(.43f, .08f, .83f, .31f)
        fun dismissalOpacity(initial: Float, elapsedMs: Double) =
            initial * (1 - exitFade.transform((elapsedMs / 150).toFloat()))
    }
}
