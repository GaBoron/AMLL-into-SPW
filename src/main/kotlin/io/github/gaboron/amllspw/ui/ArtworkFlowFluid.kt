package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import io.github.gaboron.amllspw.core.NativeCore
import io.github.gaboron.amllspw.core.NativeHandle

internal const val FLOW_FIELD_SIZE = 48
private const val INPUT_CAPACITY = 12

private object NativeFluid {
    init { NativeCore.load() }
    external fun create(): Long
    external fun release(id: Long)
    external fun advance(
        id: Long, seconds: Float, input: FloatArray, count: Int, pixels: ByteArray, bounds: FloatArray,
    ): Int
}

/** Coalesce pointer events and hand the shader one texture for each native simulation step. */
internal class ArtworkFlowFluid {
    private val engine by lazy { NativeHandle(NativeFluid.create(), NativeFluid::release) }
    private val input = FloatArray(INPUT_CAPACITY * 4)
    private var count = 0
    val pixels = ByteArray(FLOW_FIELD_SIZE * FLOW_FIELD_SIZE * 4)
    val bounds = FloatArray(4)
    var revision = 0L
        private set
    var visible = false
        private set

    fun move(from: Offset, to: Offset) {
        if (from == to) return
        val index = count.coerceAtMost(INPUT_CAPACITY - 1) * 4
        if (count < INPUT_CAPACITY) {
            input[index] = from.x
            input[index + 1] = from.y
            count++
        }
        input[index + 2] = to.x
        input[index + 3] = to.y
    }

    fun advance(seconds: Float) {
        if (count == 0 && !visible) return
        val status = engine.access { NativeFluid.advance(it, seconds, input, count, pixels, bounds) }
        if (status == PENDING) return // Keep all pending input until the next simulation step.
        count = 0
        visible = status == PUBLISHED
        if (visible) revision++
    }

    private companion object {
        const val PENDING = 1
        const val PUBLISHED = 2
    }
}
