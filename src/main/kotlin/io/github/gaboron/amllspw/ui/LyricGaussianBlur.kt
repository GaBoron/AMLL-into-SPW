package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.core.NativeCore
import io.github.gaboron.amllspw.core.NativeHandle

private object NativeBlur {
    init { NativeCore.load() }
    external fun create(): Long
    external fun release(id: Long)
    external fun apply(id: Long, alpha: ByteArray, width: Int, height: Int, scale: Int, sigma: Float): ByteArray
}

/** Keep the scratch buffers on the native worker. Closing does not wait for an in-flight pass. */
internal class LyricGaussianBlur : AutoCloseable {
    private var buffers: NativeHandle? = null
    private var closed = false

    @Synchronized
    private fun handle(): NativeHandle {
        check(!closed)
        return buffers ?: NativeHandle(NativeBlur.create(), NativeBlur::release).also { buffers = it }
    }

    fun rgba(alpha: ByteArray, request: LyricBlurComposite.Request): ByteArray = handle().access {
        NativeBlur.apply(it, alpha, request.width, request.height, request.scale, request.radius)
    }

    @Synchronized
    fun clear() {
        buffers?.close()
        buffers = null
    }

    @Synchronized
    override fun close() {
        closed = true
        clear()
    }

    companion object {
        // Shared texture dimensions for the Skia compositor and its cache budget.
        fun sampleScale(sigma: Float): Int = when {
            sigma >= 6.75f -> 4
            sigma >= 3.25f -> 2
            else -> 1
        }
    }
}

/** A small scale space is enough for a continuous focus transition; no per-frame kernels. */
internal class LyricBlurLevels(originalStep: Float? = null, scale: Float = 1f) {
    // Resting rows should sample one image. Interpolate only while focus is changing.
    private val radii = if (originalStep == null) FloatArray(MAX_LYRIC_BLUR_DEPTH + 1) { lyricBlurRadius(it) * scale }
        else FloatArray(kotlin.math.ceil(MAX_LYRIC_BLUR_RADIUS / originalStep).toInt() + 1) {
            minOf(MAX_LYRIC_BLUR_RADIUS, it * originalStep) * scale
        }
    val count: Int get() = radii.size

    data class Blend(val lower: Int, val fraction: Float) {
        val upper: Int get() = if (fraction > 0f) lower + 1 else lower
    }

    fun radius(level: Int): Float = radii[level]

    fun blend(radius: Float): Blend {
        val amount = radius.coerceIn(0f, radii.last())
        var upper = 0
        while (upper < radii.size && radii[upper] < amount) upper++
        if (upper == 0 || amount == radii[upper]) return Blend(upper, 0f)
        val lower = upper - 1
        return Blend(lower, (amount - radii[lower]) / (radii[upper] - radii[lower]))
    }
}
