package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.core.NativeHandle

internal class InterludeSnapshot {
    internal val values = FloatArray(5)
    var active = false
        internal set
    val scale get() = values[0]
    val opacity get() = values[1]
    val dots = FloatArray(3)
}

internal class InterludeAnimation {
    private val handle = NativeHandle(NativeTime.dots(), NativeTime::dropDots)
    private val layout = LongArray(3)
    val snapshot = InterludeSnapshot()
    var layoutInterval: LyricTimeline.Interlude? = null
        private set

    fun update(interval: LyricTimeline.Interlude?, positionMs: Long, dtMs: Double, playing: Boolean?, reset: Boolean) {
        handle.access { NativeTime.interval(it, interval?.start ?: 0, interval?.end ?: 0, interval?.beforeGroup ?: -1,
            positionMs, dtMs, playing.code(), reset, layout, snapshot.values) }
        snapshot.active = layout[2] >= 0
        snapshot.values.copyInto(snapshot.dots, startIndex = 2)
        layoutInterval = if (!snapshot.active) null else if (interval != null) interval
            else LyricTimeline.Interlude(layout[0], layout[1], layout[2].toInt())
    }
}
