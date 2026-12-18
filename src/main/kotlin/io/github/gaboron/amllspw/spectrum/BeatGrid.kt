package io.github.gaboron.amllspw.spectrum

import kotlin.math.floor
import kotlin.math.roundToLong

/** Absolute song time of the first detected accent, including any silent or unmetered intro. */
internal data class BeatGrid(val periodMs: Double, val firstBeatMs: Double) {
    init {
        require(periodMs > 0 && periodMs.isFinite() && firstBeatMs.isFinite())
    }

    // Round each absolute beat once. Never extrapolate backwards into the intro.
    fun frameAtOrAfter(frame: Long, rate: Int): Long {
        val index = floor((frame * 1000.0 / rate - firstBeatMs) / periodMs).coerceAtLeast(0.0)
        fun at(i: Double) = ((firstBeatMs + i * periodMs) * rate / 1000).roundToLong()
        val candidate = at(index)
        return if (candidate >= frame) candidate else at(index + 1)
    }
}

/** Used with the PCM sample clock or, on host output, millisecond transport positions. */
internal class BeatCursor(private val rate: Int) {
    private var grid: BeatGrid? = null
    private var next = 0L
    private var last: Long? = null

    fun reset() {
        grid = null
        last = null
    }

    fun due(beats: BeatGrid, frame: Long): Boolean {
        if (beats !== grid) {
            grid = beats
            // A revised phase can put the same kick a few milliseconds later.
            // Only apply this guard after an actual hit, never on start or seek.
            val earliest = last?.let { it + (beats.periodMs * rate * .35 / 1000).roundToLong() }
            next = beats.frameAtOrAfter(maxOf(frame, earliest ?: frame), rate)
        }
        if (frame < next) return false
        last = frame
        next = beats.frameAtOrAfter(frame + 1, rate)
        return true
    }
}
