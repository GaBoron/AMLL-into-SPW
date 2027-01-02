package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.interop.PlaybackIdentity
import io.github.gaboron.amllspw.spectrum.SpectrumFrame
import io.github.gaboron.amllspw.ui.PlayerQueue
import io.github.gaboron.amllspw.ui.PlayerQueueEntry
import java.lang.management.ManagementFactory
import javax.management.MBeanServer
import javax.management.ObjectName
import javax.management.openmbean.CompositeData

/** JDK-only process-local contract, shared by independently loaded playback plugins. */
internal class ExternalPlaybackClient(private val server: MBeanServer = ManagementFactory.getPlatformMBeanServer()) {
    fun snapshot(): ExternalPlayback? = runCatching {
        server.queryNames(SOURCES, null).mapNotNull(::snapshot)
            .maxWithOrNull(compareBy<ExternalPlayback> { it.activatedAtNanos }.thenBy { it.sourceName.canonicalName })
    }.getOrNull()

    private fun snapshot(source: ObjectName): ExternalPlayback? = runCatching {
        if (server.getAttribute(source, "ProtocolVersion") != 1) return null
        val value = server.getAttribute(source, "Snapshot") as? CompositeData ?: return null
        if (value["active"] != true) return null
        val updated = value.number("updatedAtNanos")
        if (updated != 0L && System.nanoTime() - updated !in 0L..15_000_000_000L) return null
        ExternalPlayback(
            mode = externalModes[value.text("playbackMode")],
            queueAvailable = value.containsKey("queueAvailable") && value["queueAvailable"] == true,
            spectrumAvailable = value.containsKey("spectrumAvailable") && value["spectrumAvailable"] == true,
            sourceName = source, activatedAtNanos = value.number("activatedAtNanos"),
            provider = value.text("provider"), sessionId = value.text("sessionId"),
            lyricsRevision = if (value.containsKey("lyricsRevision")) (value["lyricsRevision"] as? Number)?.toLong() else null,
            revision = value.number("revision"), trackRevision = value.number("trackRevision"),
            uri = value.text("uri"), title = value.text("title"), artist = value.text("artist"),
            album = value.text("album"), coverUrl = value.text("coverUrl"),
            durationMs = value.number("durationMs").coerceAtLeast(0),
            positionMs = value.number("positionMs").coerceAtLeast(0),
            sampledAtNanos = value.number("sampledAtNanos"), playing = value["playing"] == true,
            volumePercent = value.number("volumePercent").coerceIn(0, 100).toInt(),
            playbackSpeed = (if (value.containsKey("playbackSpeed")) value["playbackSpeed"] as? Number else null)
                ?.toDouble()?.takeIf { it.isFinite() && it in .1..8.0 } ?: 1.0,
        ).takeIf { it.provider.isNotBlank() && it.sessionId.isNotBlank() && it.uri.isNotBlank() }
    }.getOrNull()

    /** The initial selection doubles as the pre-read identity check. Discard a raced poll entirely. */
    fun poll(previous: ExternalPlayback?, accept: (ExternalPlayback?) -> Unit) {
        val track = snapshot() ?: return accept(null)
        if (previous?.identity == track.identity && track.lyricsRevision != null &&
            track.lyricsRevision == previous.lyrics?.revision) {
            return accept(track.copy(lyrics = previous.lyrics))
        }
        val lyrics = readLyrics(track)
        val current = snapshot() ?: return
        if (current.identity != track.identity || current.lyricsRevision != track.lyricsRevision) return
        if (lyrics != null && current.lyricsRevision != null && current.lyricsRevision != lyrics.revision) return
        accept(current.copy(lyrics = lyrics))
    }

    private fun readLyrics(track: ExternalPlayback): ExternalLyrics? = runCatching {
        val value = server.getAttribute(track.sourceName, "Lyrics") as? CompositeData ?: return null
        if (value.text("sessionId") != track.sessionId || value.number("trackRevision") != track.trackRevision ||
            value.text("uri") != track.uri) return null
        if (value.text("content").length > 2_000_000 || value.text("spl").length > 2_000_000) return null
        if (value.number("offsetMs") !in -600_000L..600_000L) return null
        ExternalLyrics(value.text("format"), value.text("content"), value.text("spl"),
            value.number("offsetMs"), value.number("revision"))
    }.onFailure { AmllLog.debug { "外部歌词读取失败 type=${it.javaClass.simpleName}" } }.getOrNull()

    private fun supports(operations: Array<javax.management.MBeanOperationInfo>, name: String, signature: List<String>) =
        operations.any { op ->
            op.name == name && op.signature.size == signature.size &&
                op.signature.indices.all { op.signature[it].type == signature[it] }
        }

    fun seek(track: ExternalPlayback, positionMs: Long): Boolean = runCatching {
        val operations = server.getMBeanInfo(track.sourceName).operations
        if (snapshot()?.identity != track.identity) return false
        if (supports(operations, "control", CONTROL_SIGNATURE_LIST)) {
            server.invoke(track.sourceName, "control",
                arrayOf<Any>(track.sessionId, track.trackRevision, track.uri, "seek", positionMs.coerceAtLeast(0)),
                CONTROL_SIGNATURE) == true
        } else if (supports(operations, "seekToIdentity", SEEK_IDENTITY_SIGNATURE_LIST)) {
            server.invoke(track.sourceName, "seekToIdentity",
                arrayOf<Any>(track.sessionId, track.trackRevision, track.uri, positionMs.coerceAtLeast(0)),
                SEEK_IDENTITY_SIGNATURE) == true
        } else if (supports(operations, "seekTo", SEEK_SIGNATURE_LIST)) {
            server.invoke(track.sourceName, "seekTo", arrayOf<Any>(track.uri, positionMs.coerceAtLeast(0)), SEEK_SIGNATURE) == true
        } else false
    }.getOrDefault(false)

    fun supportsTransport(track: ExternalPlayback): Boolean = runCatching {
        val operations = server.getMBeanInfo(track.sourceName).operations
        supports(operations, "control", CONTROL_SIGNATURE_LIST) ||
            TRANSPORT_COMMANDS.all { command -> supports(operations, command, emptyList()) }
    }.getOrDefault(false)

    fun volume(track: ExternalPlayback, percent: Int): Boolean = runCatching {
        if (snapshot()?.identity != track.identity) return false
        val operations = server.getMBeanInfo(track.sourceName).operations
        if (supports(operations, "control", CONTROL_SIGNATURE_LIST)) {
            server.invoke(track.sourceName, "control",
                arrayOf<Any>(track.sessionId, track.trackRevision, track.uri, "volume", percent.coerceIn(0, 100).toLong()), CONTROL_SIGNATURE) == true
        } else if (supports(operations, "setVolume", SET_VOLUME_SIGNATURE_LIST)) {
            server.invoke(track.sourceName, "setVolume", arrayOf<Any>(percent.coerceIn(0, 100)), SET_VOLUME_SIGNATURE) == true
        } else false
    }.getOrDefault(false)

    fun transport(track: ExternalPlayback, command: String): Boolean = runCatching {
        if (command !in TRANSPORT_COMMANDS || snapshot()?.identity != track.identity) return false
        val operations = server.getMBeanInfo(track.sourceName).operations
        if (supports(operations, "control", CONTROL_SIGNATURE_LIST)) {
            server.invoke(track.sourceName, "control",
                arrayOf<Any>(track.sessionId, track.trackRevision, track.uri, command, 0L), CONTROL_SIGNATURE) == true
        } else if (supports(operations, command, emptyList())) {
            // Older sources expose transport without identity arguments; recheck immediately before dispatch.
            if (snapshot()?.identity != track.identity) return false
            server.invoke(track.sourceName, command, emptyArray<Any>(), emptyArray<String>())
            true
        } else false
    }.getOrDefault(false)

    fun command(track: ExternalPlayback, command: String, value: Long): Boolean = runCatching {
        if (snapshot()?.identity != track.identity) return false
        server.invoke(track.sourceName, "control", arrayOf<Any>(track.sessionId, track.trackRevision,
            track.uri, command, value), CONTROL_SIGNATURE) == true
    }.getOrDefault(false)

    private fun read(track: ExternalPlayback, name: String) = runCatching {
        server.invoke(track.sourceName, name, arrayOf<Any>(track.sessionId, track.trackRevision, track.uri),
            READ_SIGNATURE) as? Array<*>
    }.getOrNull()

    fun spectrum(track: ExternalPlayback): SpectrumFrame? =
        if (track.spectrumAvailable && track.playing) decodeSpectrum(read(track, "spectrum")) else null

    fun queue(track: ExternalPlayback): PlayerQueue? {
        if (!track.queueAvailable) return null
        val rows = decodeQueue(read(track, "queue")) ?: return null
        val entries = listOf(PlayerQueueEntry("current", track.title, track.artist)) + rows
        return PlayerQueue(entries, emptyList(), "current", random = false)
    }

    private companion object {
        val SOURCES = ObjectName("dev.gaboron.spw:type=ExternalPlayback,version=1,*")
        val CONTROL_SIGNATURE = arrayOf("java.lang.String", "long", "java.lang.String", "java.lang.String", "long")
        val CONTROL_SIGNATURE_LIST = CONTROL_SIGNATURE.toList()
        val SEEK_IDENTITY_SIGNATURE = arrayOf("java.lang.String", "long", "java.lang.String", "long")
        val SEEK_IDENTITY_SIGNATURE_LIST = SEEK_IDENTITY_SIGNATURE.toList()
        val SEEK_SIGNATURE = arrayOf("java.lang.String", "long")
        val SEEK_SIGNATURE_LIST = SEEK_SIGNATURE.toList()
        val READ_SIGNATURE = arrayOf("java.lang.String", "long", "java.lang.String")
        val SET_VOLUME_SIGNATURE = arrayOf("int")
        val SET_VOLUME_SIGNATURE_LIST = SET_VOLUME_SIGNATURE.toList()
        val TRANSPORT_COMMANDS = setOf("play", "pause", "previous", "next")
    }
}

internal val externalModes = linkedMapOf("sequential" to "CircleEnd", "repeatAll" to "Circle",
    "repeatOne" to "RepeatOne", "shuffle" to "Random")

internal fun decodeSpectrum(data: Array<*>?): SpectrumFrame? {
    if (data == null || data.size !in 2..3) return null
    val rate = (data[0] as? Int)?.takeIf { it in 8000..384000 } ?: return null
    fun bins(index: Int) = (data.getOrNull(index) as? FloatArray)?.takeIf { samples ->
        samples.size in 16..32768 && samples.all { it.isFinite() && it >= 0 }
    }?.copyOf()
    return SpectrumFrame(bins(1) ?: return null, rate, bins(2))
}

internal fun decodeQueue(rows: Array<*>?): List<PlayerQueueEntry>? {
    if (rows == null || rows.size > 500) return null
    val tokens = mutableSetOf<Long>()
    return rows.map { raw ->
        val row = raw as? Array<*> ?: return null
        val token = (row.getOrNull(0) as? String)?.toLongOrNull() ?: return null
        if (token <= 0 || !tokens.add(token)) return null
        PlayerQueueEntry(token.toString(), (row.getOrNull(1) as? String)?.take(512) ?: return null,
            (row.getOrNull(2) as? String)?.take(512) ?: return null)
    }
}

internal data class ExternalPlayback(
    val sourceName: ObjectName, val activatedAtNanos: Long,
    val provider: String, val sessionId: String, val revision: Long, val trackRevision: Long,
    val uri: String, val title: String, val artist: String, val album: String, val coverUrl: String,
    val durationMs: Long, val positionMs: Long, val sampledAtNanos: Long, val playing: Boolean,
    val volumePercent: Int, val playbackSpeed: Double,
    val lyricsRevision: Long?, val lyrics: ExternalLyrics? = null,
    val mode: String? = null, val queueAvailable: Boolean = false, val spectrumAvailable: Boolean = false,
) {
    val identity = PlaybackIdentity.External(sourceName, provider, sessionId, trackRevision, uri)
    val trackId: String by lazy {
        "external:" + listOf(sourceName.canonicalName, provider, sessionId, trackRevision.toString(), uri)
            .joinToString("") { "${it.length}:$it" }
    }
    val artworkKey: String get() = "$trackId${coverUrl.length}:$coverUrl"

    fun currentPosition(): Long {
        val elapsed = if (playing) ((System.nanoTime() - sampledAtNanos) / 1_000_000L).coerceAtLeast(0) else 0
        val position = (positionMs.toDouble() + elapsed * playbackSpeed).toLong()
        return if (durationMs > 0) position.coerceIn(0, durationMs) else position.coerceAtLeast(0)
    }
}

internal data class ExternalLyrics(val format: String, val content: String, val spl: String, val offsetMs: Long, val revision: Long)

private fun CompositeData.text(key: String): String = if (containsKey(key)) get(key) as? String ?: "" else ""
private fun CompositeData.number(key: String): Long = if (containsKey(key)) (get(key) as? Number)?.toLong() ?: 0 else 0
