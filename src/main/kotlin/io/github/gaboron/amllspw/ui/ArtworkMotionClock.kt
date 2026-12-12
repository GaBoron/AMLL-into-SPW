package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.timeline.PlaybackClock

/** Share the enhanced flow's pause curve while keeping video at its native rate during playback. */
internal class ArtworkMotionClock {
    private var previous = Long.MIN_VALUE
    private var nextSample = Long.MIN_VALUE
    private var speed = 1.0
    private var target = 1.0
    var elapsed = 0.0
        private set

    fun advance(now: Long, playback: (() -> PlaybackClock.Sample)?): Double {
        if (playback != null && now >= nextSample) {
            target = if (playback().playing == false) FLOW_PAUSED / FLOW_PLAYING else 1.0
            nextSample = now + 100_000_000L
        }
        if (previous == Long.MIN_VALUE) {
            previous = now
            speed = target
        }
        elapsed = (now - previous) / 1_000_000_000.0
        previous = now
        speed += (target - speed) * (elapsed / .25).coerceIn(0.0, 1.0)
        return elapsed * speed
    }

    companion object {
        const val FLOW_PLAYING = 1.45
        private const val FLOW_PAUSED = .36
    }
}
