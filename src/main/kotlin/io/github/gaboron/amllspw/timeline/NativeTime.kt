package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.core.NativeCore

internal fun Boolean?.code() = when (this) { true -> 1; false -> 0; null -> -1 }

internal object NativeTime {
    init { NativeCore.load() }
    external fun createClock(): Long
    external fun dropClock(id: Long)
    external fun event(id: Long, key: String, nanos: Long, op: Int, position: Long, flag: Int, rate: Double)
    external fun sample(id: Long, key: String, nanos: Long, out: LongArray)
    external fun createDisplay(): Long
    external fun dropDisplay(id: Long)
    external fun display(id: Long, raw: Long, nanos: Long, playing: Int, generation: Long, rate: Float, out: LongArray)
    external fun timeline(rows: LongArray, original: Boolean, layout: LongArray): Long
    external fun dropTimeline(id: Long)
    external fun frame(id: Long, ms: Long, out: LongArray): Int
    external fun pick(paired: Boolean, a: Long, start: Long, end: Long): Boolean
    external fun loopTarget(a: Long, b: Long, offset: Long, duration: Long, position: Long,
        playing: Int, requested: Long, generation: Long): Long
    external fun bezier(x1: Float, y1: Float, x2: Float, y2: Float, progress: Float): Float
    external fun spring(mode: Int, x: Float, v: Float, stiffness: Float, damping: Float,
        target: Float, dt: Float, previous: Float, delay: Float): Long
    external fun envelope(state: FloatArray, active: Boolean, dt: Float, snap: Boolean)
    external fun createWords(input: LongArray, background: Boolean): Long
    external fun dropWords(id: Long)
    external fun words(id: Long, now: Long, includeTransforms: Boolean, output: FloatArray)
    external fun annotation(input: LongArray, now: Long, background: Boolean): Long
    external fun dots(): Long
    external fun dropDots(id: Long)
    external fun interval(id: Long, start: Long, end: Long, before: Int, now: Long, dt: Double,
        playing: Int, reset: Boolean, layout: LongArray, values: FloatArray)
}
