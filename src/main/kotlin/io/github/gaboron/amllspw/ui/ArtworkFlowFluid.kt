package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import io.github.gaboron.amllspw.nativebridge.NativeCabinet

internal const val FLOW_FIELD_SIZE = 48

/** Compose owns the display texture only. The velocity/pressure/wake fields live across the border. */
internal class ArtworkFlowFluid : AutoCloseable {
    private val id = NativeCabinet.receipt(30, 8).getLong()
    private val cleanup = NativeCabinet.reclaimWhenCollected(this, 32, id)
    private var closed = false
    private val pointerDocket = FloatArray(48)
    private var count = 0
    val pixels = ByteArray(FLOW_FIELD_SIZE * FLOW_FIELD_SIZE * 4).apply {
        for (offset in indices step 4) {
            this[offset] = 128.toByte()
            this[offset + 1] = 128.toByte()
            this[offset + 3] = -1
        }
    }
    val bounds = FloatArray(4)
    var revision = 0L; private set
    var visible = false; private set

    fun move(from: Offset, to: Offset) {
        if (closed || from == to || listOf(from.x, from.y, to.x, to.y).any { !it.isFinite() || it !in -8f..8f }) return
        val i = count.coerceAtMost(11) * 4
        if (count < 12) {
            pointerDocket[i] = from.x; pointerDocket[i + 1] = from.y
            count++
        }
        pointerDocket[i + 2] = to.x; pointerDocket[i + 3] = to.y
    }

    fun advance(seconds: Float) {
        if (closed || !seconds.isFinite() || seconds < 0f || (count == 0 && !visible && !pending)) return
        val reply = NativeCabinet.receipt(31, 27 + pixels.size) {
            long(id); float(seconds); int(count)
            for (i in 0 until count * 4) float(pointerDocket[i])
        }
        count = 0
        visible = reply.get().toInt() != 0
        revision = reply.getLong()
        pending = reply.get().toInt() != 0
        if (reply.get().toInt() != 0) {
            for (i in bounds.indices) bounds[i] = reply.getFloat()
            reply.get(pixels)
        }
    }

    private var pending = false

    override fun close() {
        if (!closed) { closed = true; cleanup.clean() }
    }
}
