package io.github.gaboron.amllspw.host

/** Keeps native seeks inside the decoder and lets natural playback own the track change. */
internal class NativeEndSeek {
    private data class Request(val trackKey: String, val duration: Long, val time: Long)
    private var last: Request? = null

    // Called only by the serial seek worker. An ordinary seek or a failed final seek permits a new attempt.
    fun target(trackKey: String, position: Long, duration: Long, now: Long = System.nanoTime()): Long? {
        val target = position.coerceAtLeast(0L)
        if (duration <= 0L) return target
        val safeEnd = duration - (duration / 20).coerceIn(1L, 250L)
        if (target < safeEnd) {
            clear()
            return target
        }
        val previous = last
        if (previous?.trackKey == trackKey && previous.duration == duration && now - previous.time < 1_000_000_000L)
            return null
        last = Request(trackKey, duration, now)
        return safeEnd
    }

    fun clear() { last = null }
}
