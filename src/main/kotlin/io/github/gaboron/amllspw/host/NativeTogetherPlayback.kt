package io.github.gaboron.amllspw.host

import io.github.gaboron.spwhooks.playback.TogetherBindings

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import io.github.gaboron.amllspw.interop.TrackIdentity
import io.github.gaboron.amllspw.timeline.PlaybackClock

/** SPW 1.20 presents a remote item independently of the Pisces decoder and local library. */
internal class NativeTogetherPlayback(loader: ClassLoader) : TogetherBindings(loader) {
    fun identity(): TrackIdentity? = currentId()?.let { TrackIdentity(it, "") }

    /** Use the session-scoped media ID, not the sender's library ID or the queue cursor. */
    fun read(): TogetherFrame? {
        val current = session.invoke(companion) ?: return null
        val state = playback.invoke(instance) ?: return null
        val key = mediaId(state) ?: return null
        val remote = trackFor.invoke(current, key) ?: return null
        val item = MediaItem(
            title.invoke(remote) as String, artist.invoke(remote) as String,
            album.invoke(remote) as String, albumArtist.invoke(remote) as String, "",
            id = key, duration = duration.invoke(remote) as Long,
        )
        val frame = TogetherFrame(
            item, lyrics.invoke(remote) as String?, cover.invoke(remote) as ByteArray?,
            position.invoke(progress.invoke(state)) as Long,
            playing.invoke(state) == true && buffering.invoke(state) != true,
            (speed.invoke(state) as Float).toDouble(),
        )
        return frame.takeIf { session.invoke(companion) === current && currentId() == key && listening() }
    }
}

internal class TogetherFrame(
    val media: MediaItem,
    val spl: String?,
    val cover: ByteArray?,
    private val positionMs: Long,
    private val playing: Boolean,
    private val speed: Double,
) {
    fun artworkChanged(previous: TogetherFrame?): Boolean =
        previous?.media?.id != media.id || !cover.contentEquals(previous.cover)

    fun sync(clock: PlaybackClock) {
        val key = "${media.id}|"
        if (clock.playingState(key) != playing) clock.playing(key, playing)
        clock.sync(key, positionMs, knownRate = speed)
    }
}
