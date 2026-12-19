package io.github.gaboron.amllspw.spectrum

import io.github.gaboron.amllspw.core.NativeCore

/** One transfer per FFT packet and one per rendered frame, independent of the band count. */
internal object NativeSpectrum {
    init { NativeCore.load() }
    external fun create(bands: Int): Long
    external fun release(id: Long)
    external fun accept(
        id: Long, rate: Int, full: FloatArray?, detail: FloatArray?, seconds: Float, bass: Boolean,
    ): Boolean
    external fun advance(id: Long, seconds: Float, output: FloatArray): Boolean
}
