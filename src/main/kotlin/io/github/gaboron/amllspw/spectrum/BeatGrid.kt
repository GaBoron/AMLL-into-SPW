package io.github.gaboron.amllspw.spectrum

import kotlin.math.floor
import kotlin.math.roundToLong

/** The accent is an absolute song timestamp. An estimate can supply tempo before phase is reliable. */
internal data class BeatGrid(val periodMs: Double, val firstBeatMs: Double, val estimated: Boolean = false) {
    init {
        require(periodMs > 0 && periodMs.isFinite() && firstBeatMs.isFinite())
    }

    // A scan can find its strongest accent ahead of playback. Count backwards
    // from that accent too, so the intro follows the same pulse without waiting.
    fun frameAtOrAfter(frame: Long, rate: Int): Long {
        val index = floor((frame * 1000.0 / rate - firstBeatMs) / periodMs)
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
        next = 0L
    }

    fun due(beats: BeatGrid?, frame: Long): Boolean {
        val previous = last
        if (beats !== grid) {
            grid = beats
            if (previous != null) next = schedule(frame, previous)
        }
        // Start or seek immediately, even while the first scan is still running.
        if (frame < next) return false
        last = frame
        next = schedule(frame, frame)
        return true
    }

    private fun schedule(frame: Long, previous: Long): Long {
        val beats = grid ?: return previous + rate / 2
        // A recalibrated beat may be just behind or ahead of the last jump.
        // Skip duplicates but don't let a correction postpone the next jump indefinitely.
        val earliest = previous + (beats.periodMs * rate * .35 / 1000).roundToLong()
        return beats.frameAtOrAfter(maxOf(frame, earliest), rate)
    }
}
