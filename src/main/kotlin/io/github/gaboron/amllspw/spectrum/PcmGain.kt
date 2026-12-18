package io.github.gaboron.amllspw.spectrum

import kotlin.math.*

/** Linked channels keep the stereo image intact. Timing follows sample frames, never a JVM timer. */
internal class PcmGain(mode: VolumeMode, private val rate: Int, private val channels: Int) {
    private val envelope = LoudnessEnvelope(mode)
    private val steps = VolumeSteps()
    private val blockFrames = max(1, rate / 2000)
    private val decay = exp(-blockFrames / (.040 * rate))
    private val bassFilter = 1.0 - exp(-2 * PI * 150 / rate)
    private val bass = DoubleArray(channels)
    private var previousPeak = 0.0
    private var previousBass = 0.0
    private var gain = .5f

    fun reset() {
        envelope.reset()
        steps.reset()
        previousPeak = 0.0
        previousBass = 0.0
        bass.fill(0.0)
        gain = .5f
    }

    /** Measure continuously, hold each audible setting for half a second and ramp only at changes. */
    fun render(samples: FloatArray, count: Int, output: ByteArray, scale: Float): Float {
        require(count in 1..samples.size && count % channels == 0 && output.size >= count * 2)
        var start = 0
        while (start < count) {
            val end = min(count, start + blockFrames * channels)
            val frames = (end - start) / channels
            var peak = 0.0
            var low = 0.0
            for (i in start until end) {
                val sample = samples[i].toDouble()
                check(sample.isFinite())
                val channel = i % channels
                bass[channel] += bassFilter * (sample - bass[channel])
                low = max(low, abs(bass[channel]))
                peak = max(peak, abs(sample))
            }
            // Compare with a decaying peak, not the last sub-millisecond window.
            // Otherwise every zero crossing of a sustained bass note looks like a kick.
            // Seed the low band after silence or a seek so filter warm-up isn't a second hit.
            if (previousPeak <= .0001) previousBass = peak
            val strength = if (previousPeak > .0001) max(
                (peak - previousPeak * 1.35) / (previousPeak + .025),
                (low - previousBass * 1.45) / (previousBass + .02),
            ).coerceIn(0.0, 1.0) else 0.0
            val fall = if (frames == blockFrames) decay else exp(-frames / (.040 * rate))
            previousPeak = max(peak, previousPeak * fall)
            previousBass = max(low, previousBass * fall)
            val target = if (scale <= 0f) {
                steps.reset()
                0f
            } else {
                val detected = if (previousPeak < .0001) gain
                    else envelope.pcm(previousPeak * scale, strength, frames.toFloat() / rate)
                steps.update(detected, frames.toDouble() / rate)
            }
            // Ramp per frame, not per channel. The final frame reaches the new gain.
            val step = (target - gain) / frames
            var i = start
            repeat(frames) { frame ->
                val level = gain + step * (frame + 1)
                repeat(channels) {
                    val pcm = (samples[i] * level * 32767f).roundToInt().coerceIn(-32768, 32767)
                    output[2 * i] = pcm.toByte()
                    output[2 * i + 1] = (pcm shr 8).toByte()
                    i++
                }
            }
            gain = target
            start = end
        }
        return gain
    }
}
