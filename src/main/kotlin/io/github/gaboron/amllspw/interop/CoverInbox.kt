package io.github.gaboron.amllspw.interop

import io.github.gaboron.amllspw.cover.CoverVideo

/** One active submission. A newer valid submission replaces it and owns withdrawal. */
internal class CoverInbox(currentTrack: () -> PlaybackIdentity?) : TrackInbox(currentTrack) {
    data class Entry(val provider: String, val video: CoverVideo, val revision: Long)

    private var entry: Entry? = null

    fun submit(provider: String, track: PlaybackIdentity, video: CoverVideo): Boolean = withTrack(track, false) {
        entry = Entry(provider, video, nextRevision())
        true
    }

    fun clear(provider: String, track: PlaybackIdentity): Boolean = withTrack(track, false) {
        if (entry?.provider != provider) return@withTrack false
        entry = null
        nextRevision()
        true
    }

    fun current(track: PlaybackIdentity?): Entry? = withTrack(track, null) { entry }

    override fun clearEntries() {
        entry = null
    }
}
