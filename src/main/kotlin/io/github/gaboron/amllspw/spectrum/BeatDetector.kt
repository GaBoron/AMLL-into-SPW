package io.github.gaboron.amllspw.spectrum

import io.github.gaboron.amllspw.core.NativeCore

internal object BeatDetector {
    init { NativeCore.load() }

    private external fun create(rate: Int, channels: Int, startMs: Long): Long
    private external fun release(id: Long)
    private external fun consume(id: Long, samples: FloatArray, count: Int): Boolean
    private external fun finish(id: Long, output: DoubleArray): Boolean

    /** Cancellation is observed between SPW decoder reads and bounded FFT blocks. */
    fun detect(rate: Int, channels: Int, startMs: Long, read: (FloatArray) -> Int): BeatGrid? {
        val id = create(rate, channels, startMs)
        try {
            val samples = FloatArray(16384 / channels * channels)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val count = read(samples)
                if (count == 0 || consume(id, samples, count)) break
            }
            val result = DoubleArray(3)
            return if (finish(id, result)) BeatGrid(result[0], result[1], result[2] != 0.0) else null
        } finally {
            release(id)
        }
    }
}
