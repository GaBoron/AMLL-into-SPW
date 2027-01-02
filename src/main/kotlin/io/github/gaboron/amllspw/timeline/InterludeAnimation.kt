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
    private var fadeOutInterval: LyricTimeline.Interlude? = null
    var layoutInterval: LyricTimeline.Interlude? = null
        private set

    fun update(interval: LyricTimeline.Interlude?, positionMs: Long, dtMs: Double, playing: Boolean?, reset: Boolean) {
        handle.access { NativeTime.interval(it, interval?.start ?: 0, interval?.end ?: 0, interval?.beforeGroup ?: -1,
            positionMs, dtMs, playing.code(), reset, layout, snapshot.values) }
        snapshot.active = layout[2] >= 0
        snapshot.values.copyInto(snapshot.dots, startIndex = 2)
        layoutInterval = if (!snapshot.active) {
            fadeOutInterval = null
            null
        } else if (interval != null) {
            interval
        } else {
            val start = layout[0]
            val end = layout[1]
            val before = layout[2].toInt()
            val cached = fadeOutInterval
            if (cached != null && cached.start == start && cached.end == end && cached.beforeGroup == before) cached
            else LyricTimeline.Interlude(start, end, before).also { fadeOutInterval = it }
        }
    }
}
