package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.timeline.PlaybackClock

/** Ease the enhanced background's speed without resetting its flow phase. */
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

/** Pace only the background, retaining fractional frame time on non-divisible refresh rates. */
internal class FlowCadence {
    private var deadline = Long.MIN_VALUE

    fun due(now: Long): Boolean {
        val interval = 1_000_000_000L / 60
        if (now + 1_000_000L < deadline) return false
        deadline = if (deadline == Long.MIN_VALUE || now - deadline >= interval) now + interval else deadline + interval
        return true
    }
}
