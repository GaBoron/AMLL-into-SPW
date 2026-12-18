package io.github.gaboron.amllspw.spectrum

import kotlin.math.*

/** Estimate tempo and phase from a short, unmodified portion of the song, including upcoming beats. */
internal object BeatDetector {
    private const val WINDOW_SECONDS = 12
    private const val MAX_PERIOD_MS = 1000
    private const val MIN_PERIOD_MS = 300
    private const val TOLERANCE_MS = 25
    private data class Onset(val ms: Double, val weight: Double)

    fun detect(rate: Int, channels: Int, startMs: Long, read: (FloatArray) -> Int): BeatGrid? {
        val attacks = envelope(rate, channels, read)
        if (attacks.size < 4) return null
        val threshold = max(.05, attacks.average() * 1.5)
        val peaks = ArrayList<Onset>()
        // Only the start of the file has silence before it. A seek into the
        // middle of a sustained note would otherwise manufacture an attack.
        val firstWindow = if (startMs == 0L) 0 else 1
        for (i in firstWindow until attacks.lastIndex) {
            val strength = attacks[i]
            if (strength <= threshold || (i > 0 && strength <= attacks[i - 1]) || strength < attacks[i + 1]) continue
            // Timestamp the centre of the analysis window, allowing 1 ms for the bass filter.
            val onset = Onset((i + .5) * hop(rate) * 1000.0 / rate - 1.0, sqrt(strength))
            val previous = peaks.lastOrNull()
            if (previous == null || onset.ms - previous.ms >= 60) peaks.add(onset)
            else if (onset.weight > previous.weight) peaks[peaks.lastIndex] = onset
        }
        if (peaks.size < 2) return null
        val period = estimatePeriod(peaks) ?: return null
        val fit = fitBeats(peaks, period)
        return fit.copy(firstBeatMs = startMs + fit.firstBeatMs)
    }

    private fun hop(rate: Int) = (rate + 100) / 200

    // Positive log-energy changes emphasize attacks. Measure channels separately so
    // even out-of-phase stereo and hits during a zero-volume step remain detectable.
    private fun envelope(rate: Int, channels: Int, read: (FloatArray) -> Int): DoubleArray {
        val hop = hop(rate)
        val result = DoubleArray(rate * WINDOW_SECONDS / hop)
        val samples = FloatArray(16384 / channels * channels)
        val bass = DoubleArray(channels)
        val alpha = 1 - exp(-2 * PI * 160 / rate)
        var low = 0.0
        var full = 0.0
        var previousLow = 0.0
        var previousFull = 0.0
        var frames = 0
        var index = 0
        while (index < result.size) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val count = read(samples)
            if (count == 0) break
            var offset = 0
            while (offset < count && index < result.size) {
                for (ch in bass.indices) {
                    val sample = samples[offset++].toDouble()
                    bass[ch] += alpha * (sample - bass[ch])
                    low += bass[ch] * bass[ch]
                    full += sample * sample
                }
                if (++frames < hop) continue
                val logBass = ln1p(low * 100000 / (hop * channels))
                val logFull = ln1p(full * 100000 / (hop * channels))
                val attack = max(0.0, logBass - previousLow) + .6 * max(0.0, logFull - previousFull)
                // Prefer a kick over a quiet offbeat with a similarly sharp attack.
                result[index++] = attack * (1 + .2 * logBass)
                previousLow = max(logBass, previousLow * .92)
                previousFull = max(logFull, previousFull * .92)
                full = 0.0
                low = 0.0
                frames = 0
            }
        }
        return result.copyOf(index)
    }

    // Sparse autocorrelation over 60–200 BPM. Also reward intervals spanning two
    // or three beats to recover the pulse when a kick is missing or syncopated.
    private fun estimatePeriod(peaks: List<Onset>): Double? {
        val scores = DoubleArray(MAX_PERIOD_MS * 3 + TOLERANCE_MS + 1)
        for ((i, first) in peaks.withIndex()) {
            for (j in i + 1 until peaks.size) {
                val second = peaks[j]
                val lag = (second.ms - first.ms).roundToInt()
                if (lag > scores.lastIndex) break
                val weight = first.weight * second.weight
                for (t in lag - TOLERANCE_MS..min(lag + TOLERANCE_MS, scores.lastIndex)) {
                    scores[t] += weight * (TOLERANCE_MS - abs(t - lag))
                }
            }
        }
        val best = (MIN_PERIOD_MS..MAX_PERIOD_MS).maxBy { period ->
            val pulse = scores[period] + .6 * scores[2 * period] + .4 * scores[3 * period]
            pulse / (1 + .12 * abs(ln(period / 500.0)))
        }
        if (scores[best] + scores[2 * best] + scores[3 * best] == 0.0) return null
        return best.toDouble()
    }

    private fun fitBeats(peaks: List<Onset>, period: Double): BeatGrid {
        fun error(ms: Double): Double = abs(ms - round(ms / period) * period)
        val phase = peaks.maxBy { candidate ->
            peaks.sumOf { it.weight * it.weight * max(0.0, TOLERANCE_MS - error(it.ms - candidate.ms)) }
        }.ms
        val aligned = peaks.filter { error(it.ms - phase) <= TOLERANCE_MS }
        // A usable tempo often emerges before enough accents agree on the phase.
        val estimate = BeatGrid(period, phase, estimated = true)
        if (aligned.size < 4 || aligned.size < .35 * (peaks.last().ms - peaks.first().ms) / period) return estimate
        // A weighted line through the matching attacks refines both phase and
        // fractional tempo, so the timing error does not grow across the window.
        var weight = 0.0
        var x = 0.0
        var y = 0.0
        var xx = 0.0
        var xy = 0.0
        for (peak in aligned) {
            val beat = round((peak.ms - phase) / period)
            weight += peak.weight
            x += beat * peak.weight
            y += peak.ms * peak.weight
            xx += beat * beat * peak.weight
            xy += beat * peak.ms * peak.weight
        }
        // Dense, irregular attacks can fill many beats by chance. Keep the old
        // grid unless the chosen phase carries substantially more than its share.
        val expected = peaks.sumOf { it.weight } * (2 * TOLERANCE_MS / period)
        if (weight < 1.65 * expected) return estimate
        val refined = (xy - x * y / weight) / (xx - x * x / weight)
        if (!refined.isFinite() || abs(refined - period) > 10.0) return estimate
        // Use an actual strong accent as the reference, including any intro offset.
        val first = aligned.first { it.weight >= .7 * weight / aligned.size }
        val firstIndex = round((first.ms - phase) / period)
        val firstBeatMs = (y - refined * x) / weight + firstIndex * refined
        return BeatGrid(refined, firstBeatMs.coerceAtLeast(0.0))
    }
}
