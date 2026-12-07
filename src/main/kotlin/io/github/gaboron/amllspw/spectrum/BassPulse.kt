package io.github.gaboron.amllspw.spectrum

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.expm1

/** Follow low-band onsets, with a slower baseline that rejects sustained bass. */
internal class BassPulse {
    private var baseline = 0.0
    private var target = 0f
    private var pendingPeak = 0f
    private var recentHits = 0.0
    private var hitGain = 1.0
    private var inStrongHit = false
    var value = 0f
        private set

    fun accept(energy: Double?, seconds: Float) {
        if (energy == null) {
            baseline = 0.0
            target = 0f
            pendingPeak = 0f
            recentHits = 0.0
            hitGain = 1.0
            inStrongHit = false
            return
        }
        val dt = seconds.coerceIn(.001f, .1f).toDouble()
        val rise = energy - baseline * 1.25 - .0015
        val onset = (rise / (.032 + baseline * .65)).coerceIn(0.0, 1.0)
        val loudness = energy / (energy + .034)
        val impact = onset * loudness
        recentHits *= exp(-dt / .24)
        // Count a strong onset only once. The next nearby hit keeps less displacement.
        if (!inStrongHit && impact >= .34) {
            hitGain = 1.0 / (1.0 + 1.7 * recentHits)
            recentHits += impact
            inStrongHit = true
        } else if (impact < .16) {
            inStrongHit = false
            hitGain = 1.0
        }
        target = (impact * hitGain).toFloat()
        pendingPeak = maxOf(pendingPeak, target)
        baseline += (energy - baseline) * -expm1(-dt / .20)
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
