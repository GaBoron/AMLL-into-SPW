package io.github.gaboron.amllspw.spectrum

import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.*

/** The stored volume belongs to the user. Only the live playback channel receives corrections. */
internal class DynamicVolume(
    private val readStored: () -> Float,
    private val playAt: (Float) -> Unit,
    private val openMeter: (() -> OutputMeter)? = null,
    private val onFailure: (Throwable) -> Unit,
) : AutoCloseable {
    private var current: Session? = null
    private var closed = false

    @Synchronized
    fun start(playing: () -> Boolean = { true }): Session? {
        if (closed) return null
        current?.close()
        return Session().also {
            current = it
            it.monitor(playing)
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        current?.close()
    }

    // A meter or decoder read can finish after page dismissal, track switch or plugin unload.
    // A retired session must neither write another frame nor restore over its successor.
    inner class Session : AutoCloseable {
        private val envelope = LoudnessEnvelope()
        private var monitor: OutputMonitor? = null
        private var live = false
        val level = MutableStateFlow<Float?>(null)
        private var lastStored: Float? = null

        internal fun monitor(playing: () -> Boolean) {
            if (openMeter != null) monitor = OutputMonitor(openMeter, playing, ::observe, onFailure)
        }

        // A real zero means silence or mute. Only an unavailable meter permits the FFT fallback.
        fun observe(peak: Float?, seconds: Float) = synchronized(this@DynamicVolume) {
            if (current !== this) return@synchronized
            if (peak == null && !live) return@synchronized
            live = peak != null
            apply { audible -> envelope.feedback(peak.takeIf { audible }, seconds) }
        }

        fun accept(frame: SpectrumFrame?, seconds: Float): Float? = synchronized(this@DynamicVolume) {
            if (current !== this) return null
            // The original signal identifies the hit even while feedback is compensating for it.
            val power = envelope.sample(frame, seconds)
            if (!live) apply { audible -> envelope.fromSource(power.takeIf { audible }, seconds) }
            level.value
        }

        private inline fun apply(targetFor: (Boolean) -> Float?) {
            try {
                val stored = storedVolume()
                val target = targetFor(stored > 0f)
                // A host shortcut can overwrite the live channel even on a steady note.
                // Reassert the same target while always honoring mute.
                val last = level.value
                if (target == null) {
                    restore(stored)
                } else if (last == null || stored != lastStored || target != last) {
                    playAt(target)
                    level.value = target
                }
                lastStored = stored
            } catch (error: Exception) {
                close()
                onFailure(error)
            }
        }

        private fun storedVolume() = readStored().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f

        private fun restore(stored: Float) {
            if (level.value == null) return
            playAt(stored)
            level.value = null
        }

        override fun close() {
            synchronized(this@DynamicVolume) {
                if (current !== this) return
                current = null
                monitor?.close()
                if (level.value != null) runCatching { restore(storedVolume()) }.onFailure(onFailure)
            }
        }
    }
}

/** Prefer the output peak. Short-window FFT energy is the fallback when output metering is unavailable. */
private class LoudnessEnvelope {
    private var volume: Double? = null
    private var previousPower = 0.0
    private var previousBass = 0.0
    private var onset = 0.0
    private var previousTarget: Double? = null
    private var elapsed = RETRIGGER
    private var beforeHit = 0.0
    private var ceiling = 1.0

    private fun reset(): Float? {
        volume = null
        previousTarget = null
        elapsed = RETRIGGER
        clearSource()
        return null
    }

    private fun clearSource(): Double? {
        previousPower = 0.0
        previousBass = 0.0
        onset = 0.0
        return null
    }

    fun feedback(peak: Float?, seconds: Float): Float? {
        if (peak == null || !peak.isFinite() || peak < .0001f || !seconds.isFinite()) return reset()
        // This signal already includes our last gain. A softer slope than the source-only
        // curve prevents alternating cuts and boosts as delayed output reaches the meter.
        val errorDb = 20.0 * log10(peak.toDouble()) - REFERENCE_DB
        val target = .08 + .77 / (1 + (5.0 / 6.0) * 10.0.pow(errorDb / 22.0))
        return follow(target, seconds, attack = .009, release = .018)
    }

    fun sample(frame: SpectrumFrame?, seconds: Float): Double? {
        if (frame == null || frame.sampleRate < 0 || frame.sampleRate in 1..7999 ||
            frame.magnitudes.size < 16 || !seconds.isFinite()) return clearSource()
        val rate = frame.sampleRate.takeIf { it > 0 } ?: 48000
        val bins = frame.detailMagnitudes?.takeIf { it.size >= 16 } ?: frame.magnitudes
        val binsPerHz = 2.0 * bins.size / rate
        val first = max(1, ceil(25 * binsPerHz).toInt())
        val bassEnd = (150 * binsPerHz).toInt()
        val last = min(bins.lastIndex, (16000 * binsPerHz).toInt())
        var power = 0.0
        var bass = 0.0
        for (index in first..last) {
            val magnitude = bins[index].toDouble()
            if (!magnitude.isFinite() || magnitude < 0.0) return clearSource()
            power += magnitude * magnitude
            if (index <= bassEnd) bass += magnitude * magnitude
        }
        // Do not amplify pauses, decoder noise or the silent tail of a fade.
        if (power < 1e-5) return clearSource()
        // Bass can break through a dense mix without a big change in total energy.
        // Ignore small ripples and avoid treating the first frame after a gap as a kick.
        if (previousPower > 0.0 && seconds in 0f.. .1f) {
            val rise = 10 * log10(power / previousPower)
            val bassRise = 10 * log10((bass + .0004) / (previousBass + .0004))
            val strength = max((rise - 2) / 6, (bassRise - 4) / 8)
            onset = max(onset, strength.coerceIn(0.0, 1.0))
        }
        previousPower = power
        previousBass = bass
        return power
    }

    fun fromSource(power: Double?, seconds: Float): Float? {
        if (power == null) return reset()
        // Fixed -18 dB reference at 50%. A soft knee leaves room for successive
        // beats on both sides of the reference, independent of the host slider.
        val dbAboveReference = 10.0 * log10(power) - REFERENCE_DB
        val target = (1.0 / (1.0 + 10.0.pow(dbAboveReference / 16.0))).coerceIn(.08, .85)
        return follow(target, seconds, attack = .024, release = .062)
    }

    private fun follow(target: Double, seconds: Float, attack: Double, release: Double): Float {
        val dt = seconds.coerceIn(.001f, .05f).toDouble()
        val previous = volume ?: target
        elapsed += seconds.coerceAtLeast(0f)
        // A loud output transient can start the hold even before its FFT arrives.
        // Only the source can deepen the dip, so our own rebound cannot pump itself.
        val drop = (previousTarget ?: target) - target
        previousTarget = target
        if (volume != null && elapsed >= RETRIGGER && (onset > 0 || drop > .06 && target < previous)) {
            elapsed = 0.0
            beforeHit = previous
            ceiling = target
        }
        val held = if (elapsed < HOLD) {
            val dip = beforeHit - min(.30, beforeHit * .5) * onset
            ceiling = minOf(ceiling, target, dip.coerceAtLeast(.08))
            ceiling
        } else target
        onset = 0.0
        val response = when {
            held < previous -> attack
            elapsed < RETRIGGER -> .040
            else -> release
        }
        val next = previous + (held - previous) * -expm1(-dt / response)
        volume = next
        return next.toFloat()
    }

    private companion object {
        const val REFERENCE_DB = -18.0
        const val HOLD = .072
        const val RETRIGGER = .15
    }
}
