package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.lyrics.LyricWord

internal data class AnnotationTimingPart(val word: LyricWord, val from: Float, val to: Float, val weight: Float)

internal class AnnotationMotion(parts: List<AnnotationTimingPart>, private val background: Boolean) {
    private val input = LongArray(parts.size * 6).apply {
        parts.forEachIndexed { i, part ->
            this[i * 6] = part.word.startMs
            this[i * 6 + 1] = part.word.endMs
            this[i * 6 + 2] = if (part.word.timed) 1 else 0
            this[i * 6 + 3] = part.from.toBits().toLong()
            this[i * 6 + 4] = part.to.toBits().toLong()
            this[i * 6 + 5] = part.weight.toBits().toLong()
        }
    }
    private var stamp = Long.MIN_VALUE
    private var bits = 0L
    private fun frame(time: Long): Long {
        if (stamp != time) {
            bits = NativeTime.annotation(input, time, background)
            stamp = time
        }
        return bits
    }
    fun progress(timeMs: Long) = Float.fromBits((frame(timeMs) ushr 32).toInt())
    fun floatLift(timeMs: Long) = Float.fromBits(frame(timeMs).toInt())
}
