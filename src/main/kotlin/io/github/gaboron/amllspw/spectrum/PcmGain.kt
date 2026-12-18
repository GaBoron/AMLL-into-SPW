package io.github.gaboron.amllspw.spectrum

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Count audio frames so device write sizes and UI refreshes do not change the timing. */
internal class PcmGain(
    private val rate: Int,
    private val channels: Int,
    private val nextLevel: () -> Float,
) {
    private val rampFrames = (rate / 2000).coerceAtLeast(1)
    private var origin = 0L
    private var frame = 0L
    private var nextBeat = 0L
    private var grid: BeatGrid? = null
    var changeFrame = 0L
        private set
    private var rampLeft = 0
    private var gain = 0f
    private var target = 0f
    private var increment = 0f

    fun reset(positionMs: Long) {
        origin = (positionMs * rate / 1000.0).roundToLong()
        frame = 0
        nextBeat = 0
        gain = 0f
    }

    /** Ramp over half a millisecond to avoid clicks, with a shared gain for all channels. */
    fun render(samples: FloatArray, count: Int, output: ByteArray, beats: BeatGrid): Float {
        require(count in 1..samples.size && count % channels == 0 && output.size >= count * 2)
        if (grid != beats) {
            grid = beats
            if (frame > 0) nextBeat = beats.nextFrame(origin + changeFrame, rate) - origin
        }
        var i = 0
        while (i < count) {
            if (frame >= nextBeat) {
                changeFrame = frame
                nextBeat = beats.nextFrame(origin + frame, rate) - origin
                target = nextLevel()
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
            frame++
        }
        return target
    }
}
