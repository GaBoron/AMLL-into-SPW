package io.github.gaboron.amllspw.spectrum

import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.*

internal enum class VolumeMode { BALANCE, GAIN }

/** Keep the largest movement heard between steps, even if the beat ends before the next step. */
internal class VolumeSteps {
    private var current: Float? = null
    private var low = .5f
    private var high = .5f
    private var elapsed = 0.0

    fun reset() {
        current = null
        elapsed = 0.0
    }

    fun update(target: Float, seconds: Double, expand: Boolean = true): Float {
        val held = current
        if (held == null) {
            current = target
            low = target
            high = target
            return target
        }
        low = min(low, target)
        high = max(high, target)
        elapsed += seconds.coerceAtLeast(0.0)
        if (elapsed < .5) return held
        elapsed %= .5
        // Expand the measured swing only. Feeding the expanded output back into
        // the range would keep a steady note bouncing indefinitely.
        val extra = if (expand) ((high - low - .01f) * 2.5f).coerceIn(0f, .18f) else 0f
        val next = if (high - held > held - low) high + extra else low - extra
        low = target
        high = target
        return next.coerceIn(.08f, .85f).also { current = it }
    }
}

/** The stored volume belongs to the user. Only the live playback channel receives corrections. */
internal class DynamicVolume(
    private val readStored: () -> Float,
    private val playAt: (Float) -> Unit,
    private val openMeter: (() -> OutputMeter)? = null,
    private val openAudio: ((String) -> PluginAudio)? = null,
    private val onFailure: (Throwable) -> Unit,
) : AutoCloseable {
    private var current: Session? = null
    private var closed = false

    @Synchronized
    fun start(mode: VolumeMode = VolumeMode.BALANCE, trackKey: String = "",
        playback: () -> PlaybackClock.Sample = { PlaybackClock.Sample(0, true, 0, 1f) }): Session? {
        if (closed) return null
        current?.close()
        return Session(mode).also {
            current = it
            it.startPlayback(trackKey, playback)
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        current?.close()
    }

    // A meter or decoder read can finish after page dismissal, track switch or plugin unload.
    // A retired session must neither write another frame nor restore over its successor.
    inner class Session(private val mode: VolumeMode) : AutoCloseable {
        private val envelope = LoudnessEnvelope(mode)
        private val steps = VolumeSteps()
        private var monitor: OutputMonitor? = null
        private var player: PcmPlayback? = null
        private var live = false
        val level = MutableStateFlow<Float?>(null)
        private var lastStored: Float? = null

        internal fun startPlayback(trackKey: String, playback: () -> PlaybackClock.Sample) {
            fun fallback() {
                if (openMeter != null) monitor = OutputMonitor(openMeter, { playback().playing == true }, ::observe, onFailure)
            }
            if (openAudio == null || trackKey.isEmpty()) return fallback()
            val output = PcmPlayback(mode, { openAudio(trackKey) }, openMeter, playback, ::storedVolume,
                ::routeAudio, onFailure) { error ->
                synchronized(this@DynamicVolume) {
                    if (current !== this) return@synchronized
                    player = null
                    restore(storedVolume())
                    fallback()
                    onFailure(error)
                }
            }
            player = output
            output.start()
        }

        // Mute only after decoding and opening the output succeeded. No host volume
        // command is involved in a beat, a ramp, or a display update.
        private fun routeAudio(gain: Float?, stored: Float) = synchronized(this@DynamicVolume) {
            if (current !== this || player == null) return@synchronized
            if (gain == null) {
                restore(stored)
            } else {
                if (level.value == null || stored != lastStored) playAt(0f)
                level.value = gain
            }
            lastStored = stored
        }

        // A real zero means silence or mute. Only an unavailable meter permits the FFT fallback.
        fun observe(peak: Float?, seconds: Float) = synchronized(this@DynamicVolume) {
            if (current !== this) return@synchronized
            if (peak == null && !live) return@synchronized
            live = peak != null
            apply(seconds) { audible -> envelope.feedback(peak.takeIf { audible }, seconds) }
        }

        fun accept(frame: SpectrumFrame?, seconds: Float): Float? = synchronized(this@DynamicVolume) {
            if (current !== this) return null
            if (player != null) return level.value
            // The original signal identifies the hit even while feedback is compensating for it.
            val power = envelope.sample(frame, seconds)
            if (!live) apply(seconds) { audible -> envelope.fromSource(power.takeIf { audible }, seconds) }
            level.value
        }

        private inline fun apply(seconds: Float, targetFor: (Boolean) -> Float?) {
            try {
                val stored = storedVolume()
                // A fallback meter already includes the previous gain. Avoid amplifying its feedback.
                val target = targetFor(stored > 0f)?.let { steps.update(it, seconds.toDouble(), expand = !live) }
                // A host shortcut can overwrite the live channel even on a steady note.
                // Reassert the same target while always honoring mute.
                val last = level.value
                if (target == null) {
                    steps.reset()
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
                runCatching { player?.close() }.onFailure(onFailure)
                if (level.value != null) runCatching { restore(storedVolume()) }.onFailure(onFailure)
            }
        }
    }
}

/** Work in attenuation coordinates, then mirror the result around 50% for gain mode. */
internal class LoudnessEnvelope(private val mode: VolumeMode) {
    private val minimum = if (mode == VolumeMode.GAIN) .15 else .08
    private var volume: Double? = null
    private var previousPower = 0.0
    private var previousBass = 0.0
    private var onset = 0.0
    private var previousTarget: Double? = null
    private var elapsed = RETRIGGER
    private var beforeHit = 0.0
    private var ceiling = 1.0

    fun reset(): Float? {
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
        // Mirroring live feedback reinforces a boost. Leave more headroom for the next beat.
        val range = if (mode == VolumeMode.GAIN) 36.0 else 22.0
        val target = .08 + .77 / (1 + (5.0 / 6.0) * 10.0.pow(errorDb / range))
        return follow(target, seconds, attack = .009, release = .018)
    }

    fun pcm(peak: Double, strength: Double, seconds: Float): Float {
        // Predict the current block at the fixed 50% reference. Feeding a delayed copy of
        // our own boost back into this path would make the next block boost itself again.
        val errorDb = 20 * log10(max(peak * .5, .0001)) - REFERENCE_DB
        val target = 1.0 / (1.0 + 10.0.pow(errorDb / 24.0))
        onset = strength
        return follow(target.coerceIn(minimum, .85), seconds, attack = 0.0, release = .018)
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

    private fun follow(requested: Double, seconds: Float, attack: Double, release: Double): Float {
        val target = requested.coerceAtLeast(minimum)
        val dt = seconds.coerceIn(.0001f, .05f).toDouble()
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
            ceiling = minOf(ceiling, target, dip.coerceAtLeast(minimum))
            ceiling
        } else target
        onset = 0.0
        val response = when {
            held < previous -> attack
            elapsed < RETRIGGER -> .040
            else -> release
        }
        val next = if (response == 0.0) held else previous + (held - previous) * -expm1(-dt / response)
        volume = next
        return (if (mode == VolumeMode.GAIN) 1.0 - next else next).toFloat()
    }

    private companion object {
        const val REFERENCE_DB = -18.0
        const val HOLD = .072
        const val RETRIGGER = .15
    }
}
