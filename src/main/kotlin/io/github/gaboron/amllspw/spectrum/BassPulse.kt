package io.github.gaboron.amllspw.spectrum

import kotlin.math.abs
import kotlin.math.expm1

/** Follow low-band onsets, with a slower baseline that rejects sustained bass. */
internal class BassPulse {
    private var baseline = 0.0
    private var target = 0f
    private var pendingPeak = 0f
    var value = 0f
        private set

    fun accept(energy: Double?, seconds: Float) {
        if (energy == null) {
            baseline = 0.0
            target = 0f
            pendingPeak = 0f
            return
        }
        val rise = energy - baseline * 1.25 - .0015
        target = (rise / (.032 + baseline * .65)).toFloat().coerceIn(0f, 1f)
        pendingPeak = maxOf(pendingPeak, target)
        baseline += (energy - baseline) * -expm1(-seconds.coerceIn(.001f, .1f) / .20)
    }

    fun advance(seconds: Float) {
        val drive = maxOf(target, pendingPeak)
        pendingPeak = 0f
        if (drive == value) return
        val response = if (drive > value) .025f else .16f
        value += (drive - value) * -expm1(-seconds / response)
        if (drive == 0f && value < .001f) value = 0f
    }

    val moving: Boolean get() = abs(target - value) >= .001f || pendingPeak - value >= .001f

    fun clear() {
        accept(null, 0f)
        value = 0f
    }
}
