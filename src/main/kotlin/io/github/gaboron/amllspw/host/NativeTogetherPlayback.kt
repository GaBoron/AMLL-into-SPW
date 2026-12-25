package io.github.gaboron.amllspw.host

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import io.github.gaboron.amllspw.interop.TrackIdentity
import io.github.gaboron.amllspw.timeline.PlaybackClock

/** SPW 1.20 presents a remote item independently of the Pisces decoder and local library. */
internal class NativeTogetherPlayback(private val loader: ClassLoader) {
    private fun service(name: String) = Class.forName("com.xuncorp.voxzen.service.$name", false, loader)

    private val ownership = service("realtime.PlaybackOwnership")
    private val owner = ownership.getField("INSTANCE").get(null)
    private val role = ownership.getMethod("getCurrentRole")
    private val live = service("realtime.DesktopLivePlayback")
    private val companion = live.getField("Companion").get(null)
    private val session = companion.javaClass.getMethod("getCurrent")
    private val trackFor = live.getMethod("trackFor", String::class.java)
    private val track = trackFor.returnType
    private val title = track.getMethod("getTitle")
    private val artist = track.getMethod("getArtist")
    private val album = track.getMethod("getAlbum")
    private val albumArtist = track.getMethod("getAlbumArtist")
    private val duration = track.getMethod("getDuration")
    private val lyrics = track.getMethod("getLyrics")
    private val cover = track.getMethod("getCover")

    private val monitor = service("PlaybackMonitor")
    private val instance = monitor.getField("INSTANCE").get(null)
    private val playback = monitor.getMethod("getCurrentRemotePlayback\$Voxzen_composeApp")
    private val media = playback.returnType.getMethod("getMediaItem")
    private val progress = playback.returnType.getMethod("getProgress")
    private val playing = playback.returnType.getMethod("isPlaying")
    private val buffering = playback.returnType.getMethod("isBuffering")
    private val speed = playback.returnType.getMethod("getSpeed")
    private val id = constructorFieldGetters(media.returnType, "Ljava/lang/String;")
        .also { require(it.size == 6) { "PiscesMediaItem 字段数量异常：${it.size}" } }
        .first()
    private val position = constructorFieldGetters(progress.returnType, "J")
        .also { require(it.size == 2) { "PiscesMediaController.Progress 字段数量异常：${it.size}" } }
        .first()

    fun listening() = (role.invoke(owner) as? Enum<*>)?.name == "SteamListener"

    private fun mediaId(state: Any): String? = media.invoke(state)?.let { id.invoke(it) as String }

    private fun currentId(): String? = playback.invoke(instance)?.let(::mediaId)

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
