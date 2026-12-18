package io.github.gaboron.amllspw.spectrum

import kotlin.math.roundToInt

/** Count audio frames so device write sizes and UI refreshes do not change the timing. */
internal class PcmGain(
    private val rate: Int,
    private val channels: Int,
    private val nextStep: () -> VolumeStep,
) {
    private val rampFrames = (rate / 2000).coerceAtLeast(1)
    private var remaining = 0
    private var rampLeft = 0
    private var gain = 0f
    private var target = 0f
    private var increment = 0f

    fun reset() {
        remaining = 0
        gain = 0f
    }

    /** Ramp over half a millisecond to avoid clicks, with a shared gain for all channels. */
    fun render(samples: FloatArray, count: Int, output: ByteArray): Float {
        require(count in 1..samples.size && count % channels == 0 && output.size >= count * 2)
        var i = 0
        while (i < count) {
            if (remaining == 0) {
                val step = nextStep()
                remaining = (rate * step.durationMs + 500) / 1000
                target = step.level
                rampLeft = rampFrames
                increment = (target - gain) / rampFrames
            }
            if (rampLeft > 0) {
                rampLeft--
                gain = if (rampLeft == 0) target else gain + increment
            }
            repeat(channels) {
                val sample = samples[i]
                check(sample.isFinite())
                val pcm = (sample * gain * 32767f).roundToInt().coerceIn(-32768, 32767)
                output[2 * i] = pcm.toByte()
                output[2 * i + 1] = (pcm shr 8).toByte()
                i++
            }
            remaining--
        }
        return target
    }
}
