package io.github.gaboron.amllspw.interop

import io.github.gaboron.amllspw.cover.CoverVideo

/** One active submission. A newer valid submission replaces it and owns withdrawal. */
internal class CoverInbox(private val currentTrack: () -> PlaybackIdentity?) : AutoCloseable {
    data class Entry(val provider: String, val video: CoverVideo, val revision: Long)

    private var identity: PlaybackIdentity? = null
    private var entry: Entry? = null
    private var revision = 0L
    private var closed = false

    fun submit(provider: String, track: PlaybackIdentity, video: CoverVideo): Boolean = withTrack(track, false) {
        entry = Entry(provider, video, ++revision)
        true
    }

    fun clear(provider: String, track: PlaybackIdentity): Boolean = withTrack(track, false) {
        if (entry?.provider != provider) return@withTrack false
        entry = null
        revision++
        true
    }

    fun current(track: PlaybackIdentity?): Entry? = withTrack(track, null) { entry }

    private fun <T> withTrack(requested: PlaybackIdentity?, fallback: T, action: () -> T): T {
        while (true) {
            val observed = synchronized(this) {
                if (closed) return fallback
                revision
            }
            // External snapshots may acquire the source plugin's locks.
            val playing = currentTrack()
            synchronized(this) {
                if (closed) return fallback
                if (observed == revision) {
                    if (identity != playing && (playing == null || identity?.matches(playing) != true)) {
                        identity = playing
                        entry = null
                        revision++
                    }
                    return if (requested != null && playing?.matches(requested) == true) action() else fallback
                }
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        identity = null
        entry = null
    }
}
