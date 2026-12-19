package io.github.gaboron.amllspw.spectrum

/** The accent is an absolute song timestamp. The engine can use tempo before phase is reliable. */
internal data class BeatGrid(val periodMs: Double, val firstBeatMs: Double, val estimated: Boolean = false)
