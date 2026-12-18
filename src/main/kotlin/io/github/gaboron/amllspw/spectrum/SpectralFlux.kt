package io.github.gaboron.amllspw.spectrum

import kotlin.math.*

/** Overlapping Hann spectra from the unmodified file, independent of UI and output timing. */
internal class SpectralFlux(private val rate: Int, private val channels: Int) {
    // About 23 ms at 44.1 kHz. Scale with sample rate to keep similar frequency resolution.
    private val size = Integer.highestOneBit(rate / 30)
    private val hop = size / 4
    val warmupHops = size / hop
    private val history = Array(channels) { FloatArray(size) }
    private val window = DoubleArray(size) { .5 - .5 * cos(2 * PI * it / size) }
    private val order = IntArray(size) { Integer.reverse(it) ushr (32 - size.countTrailingZeroBits()) }
    private val cosine = DoubleArray(size / 2) { cos(2 * PI * it / size) }
    private val sine = DoubleArray(size / 2) { -sin(2 * PI * it / size) }
    private val real = DoubleArray(size)
    private val imaginary = DoubleArray(size)

    // Use per-bin changes so a drum entering over a sustained note is visible even
    // if the total power stays constant. Balance wide bands against the few bass bins.
    private val bins = min(size / 2 - 1, 10000 * size / rate)
    private val weights = bandWeights()
    private val power = DoubleArray(bins + 1)
    private val previous = DoubleArray(bins + 1)
    private val scale = 4.0 / (size * sqrt(2.0 * channels))

    private fun bandWeights(): DoubleArray {
        val result = DoubleArray(bins + 1)
        var first = 1
        fun band(upperHz: Int, emphasis: Double) {
            val last = min(bins, upperHz * size / rate)
            if (last < first) return
            val weight = emphasis / sqrt((last - first + 1).toDouble())
            result.fill(weight, first, last + 1)
            first = last + 1
        }
        band(180, 1.8)
        band(650, 1.0)
        band(3000, .8)
        band(10000, .5)
        return result
    }

    // A sharp attack gives maximum positive flux on the rising flank of the
    // Hann window. Reference the midpoint between the two spectra being compared.
    fun onsetMs(index: Int): Double {
        val end = (index + 1) * hop
        return (end - size / 4.0 - hop / 2.0).coerceAtLeast(0.0) * 1000.0 / rate
    }

    fun analyze(seconds: Int, read: (FloatArray) -> Int): DoubleArray {
        val result = DoubleArray(rate * seconds / hop)
        val samples = FloatArray(16384 / channels * channels)
        var head = 0
        var index = 0
        while (index < result.size) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val count = read(samples)
            if (count == 0) break
            require(count in 1..samples.size && count % channels == 0)
            var offset = 0
            while (offset < count && index < result.size) {
                for (channel in history) channel[head] = samples[offset++]
                head = (head + 1) and (size - 1)
                if (head % hop == 0) result[index++] = flux(head)
            }
        }
        return result.copyOf(index)
    }

    private fun flux(head: Int): Double {
        power.fill(0.0)
        for (channel in history.indices step 2) {
            val left = history[channel]
            val right = history.getOrNull(channel + 1)
            for (i in order.indices) {
                val j = order[i]
                val source = (head + j) and (size - 1)
                real[i] = left[source] * window[j]
                imaginary[i] = if (right == null) 0.0 else right[source] * window[j]
            }
            transform()
            // Pack two real channels into one complex FFT. Summing mirrored bin
            // powers cancels the cross terms, preserving opposite-phase stereo.
            for (bin in 1..bins) {
                val mirror = size - bin
                power[bin] += real[bin] * real[bin] + imaginary[bin] * imaginary[bin] +
                    real[mirror] * real[mirror] + imaginary[mirror] * imaginary[mirror]
            }
        }
        var strength = 0.0
        for (bin in 1..bins) {
            val magnitude = ln1p(100 * scale * sqrt(power[bin]))
            // Suppress vibrato moving between adjacent bins, but retain the
            // distinction between individual low-frequency bins.
            val baseline = if (bin <= 4 || bin == bins) previous[bin]
                else maxOf(previous[bin - 1], previous[bin], previous[bin + 1])
            strength += weights[bin] * max(0.0, magnitude - baseline)
            power[bin] = magnitude
        }
        power.copyInto(previous)
        return strength
    }

    /** In-place radix-2 FFT. The window was copied into bit-reversed order above. */
    private fun transform() {
        var half = 1
        while (half < size) {
            val stride = size / (2 * half)
            var start = 0
            while (start < size) {
                for (j in 0 until half) {
                    val a = start + j
                    val b = a + half
                    val cos = cosine[j * stride]
                    val sin = sine[j * stride]
                    val x = real[b] * cos - imaginary[b] * sin
                    val y = real[b] * sin + imaginary[b] * cos
                    real[b] = real[a] - x
                    imaginary[b] = imaginary[a] - y
                    real[a] += x
                    imaginary[a] += y
                }
                start += 2 * half
            }
            half *= 2
        }
    }
}
