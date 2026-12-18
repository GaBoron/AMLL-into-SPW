package io.github.gaboron.amllspw.spectrum

import kotlin.math.*

/** The stored volume belongs to the user. Only the live playback channel receives corrections. */
internal class DynamicVolume(
    private val readStored: () -> Float,
    private val playAt: (Float) -> Unit,
    private val onFailure: (Throwable) -> Unit,
) : AutoCloseable {
    private var current: Session? = null
    private var closed = false

    @Synchronized
    fun start(): Session? {
        if (closed) return null
        current?.close()
        return Session().also { current = it }
    }

    @Synchronized
    override fun close() {
        closed = true
        current?.close()
    }

    // A decoder read can finish after a drag, page dismissal, track switch or plugin unload.
    // A retired session must neither write another frame nor restore over its successor.
    inner class Session : AutoCloseable {
        private val envelope = LoudnessEnvelope()
        private var applied: Float? = null
        private var lastStored: Float? = null

        fun accept(frame: SpectrumFrame?, seconds: Float): Float? = synchronized(this@DynamicVolume) {
            if (current !== this) return null
            try {
                val stored = storedVolume()
                val target = envelope.accept(frame.takeIf { stored > 0f }, seconds)
                // A host shortcut can overwrite the live channel even on a steady note.
                // Reassert the same target while always honoring mute.
                val last = applied
                if (target == null) {
                    restore(stored)
                } else if (last == null || stored != lastStored || abs(target - last) >= .002f) {
                    applied = target
                    playAt(target)
                }
                lastStored = stored
                applied
            } catch (error: Exception) {
                close()
                onFailure(error)
                null
            }
        }

        private fun storedVolume() = readStored().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f

        private fun restore(stored: Float) {
            if (applied == null) return
            playAt(stored)
            applied = null
        }

        override fun close() {
            synchronized(this@DynamicVolume) {
                if (current !== this) return
                current = null
                if (applied != null) runCatching { restore(storedVolume()) }.onFailure(onFailure)
            }
        }
    }
}

/** Use the short FFT before visualizer exposure. This is a spectral level estimate, not integrated LUFS. */
private class LoudnessEnvelope {
    private var volume: Double? = null

    private fun reset(): Float? {
        volume = null
        return null
    }

    fun accept(frame: SpectrumFrame?, seconds: Float): Float? {
        if (frame == null || frame.sampleRate < 0 || frame.sampleRate in 1..7999 ||
            frame.magnitudes.size < 16 || !seconds.isFinite()) return reset()
        val rate = frame.sampleRate.takeIf { it > 0 } ?: 48000
        val bins = frame.detailMagnitudes?.takeIf { it.size >= 16 } ?: frame.magnitudes
        val binsPerHz = 2.0 * bins.size / rate
        val first = max(1, ceil(25 * binsPerHz).toInt())
        val last = min(bins.lastIndex, (16000 * binsPerHz).toInt())
        var power = 0.0
        for (index in first..last) {
            val magnitude = bins[index].toDouble()
            if (!magnitude.isFinite() || magnitude < 0.0) return reset()
            power += magnitude * magnitude
        }
        // Do not amplify pauses, decoder noise or the silent tail of a fade.
        if (power < 1e-5) return reset()
        val dt = seconds.coerceIn(.001f, .05f).toDouble()
        // Fixed -18 dB reference at 50%. A soft knee leaves room for successive
        // beats on both sides of the reference, independent of the host slider.
        val dbAboveReference = 10.0 * log10(power) - REFERENCE_DB
        val target = (1.0 / (1.0 + 10.0.pow(dbAboveReference / 16.0))).coerceIn(.08, .85)
        val previous = volume ?: target
        val response = if (target < previous) .024 else .062
        val next = previous + (target - previous) * -expm1(-dt / response)
        volume = next
        return next.toFloat()
    }

    private companion object {
        const val REFERENCE_DB = -18.0
    }
}
