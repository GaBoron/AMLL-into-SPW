package io.github.gaboron.amllspw.spectrum

import kotlin.math.ceil
import kotlin.math.roundToLong

/** Anchor and period are in the source song's time, independent of playback speed. */
internal data class BeatGrid(val periodMs: Double, val anchorMs: Double) {
    init {
        require(periodMs > 0 && periodMs.isFinite() && anchorMs.isFinite())
    }

    // Round the absolute beat, never the period. A phase correction must not fire a
    // second time for the same beat if the new estimate landed just a little later.
    fun nextFrame(lastChange: Long, rate: Int): Long {
        val beat = ceil((lastChange * 1000.0 / rate - anchorMs) / periodMs + 0.35)
        return ((anchorMs + beat * periodMs) * rate / 1000).roundToLong()
    }

    companion object {
        val DEFAULT = BeatGrid(500.0, 0.0)
    }
}
