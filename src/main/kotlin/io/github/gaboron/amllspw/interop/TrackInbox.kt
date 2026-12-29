package io.github.gaboron.amllspw.interop

/** Serializes contributions for one playback identity. Each inbox owns its lock and revision. */
internal abstract class TrackInbox(private val currentTrack: () -> PlaybackIdentity?) : AutoCloseable {
    private var identity: PlaybackIdentity? = null
    private var revision = 0L
    private var closed = false

    protected abstract fun clearEntries()

    /** Cover changes also invalidate pending reads, even within the same track. */
    protected fun nextRevision(): Long = ++revision

    protected fun <T> withTrack(requested: PlaybackIdentity?, fallback: T, action: () -> T): T {
        while (true) {
            val observed = synchronized(this) {
                if (closed) return fallback
                revision
            }
            // Read outside the lock because the source may take its own locks.
            // Retry if another operation invalidated the snapshot in the meantime.
            val playing = currentTrack()
            synchronized(this) {
                if (closed) return fallback
                if (observed == revision) {
                    if (identity != playing && (playing == null || identity?.matches(playing) != true)) {
                        identity = playing
                        clearEntries()
                        revision++
                    }
                    return if (requested != null && playing?.matches(requested) == true) action() else fallback
                }
            }
        }
    }

    @Synchronized final override fun close() {
        closed = true
        identity = null
        clearEntries()
    }
}

internal val PROVIDER_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
