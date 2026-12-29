package io.github.gaboron.amllspw.interop

import javax.management.MalformedObjectNameException
import javax.management.ObjectName

/** The active playback identity used to scope plugin contributions. */
internal sealed interface PlaybackIdentity {
    data class Host(val media: TrackIdentity) : PlaybackIdentity

    data class External(
        val endpoint: ObjectName,
        val provider: String,
        val sessionId: String,
        val trackRevision: Long,
        val uri: String,
    ) : PlaybackIdentity

    fun matches(other: PlaybackIdentity): Boolean = when {
        this is Host && other is Host -> media.matches(other.media)
        else -> this == other
    }
}

internal fun hostIdentity(id: String?, path: String?): PlaybackIdentity.Host? =
    if (id == null || path == null) null else PlaybackIdentity.Host(TrackIdentity(id, path))

internal fun externalIdentity(
    endpoint: String?,
    playbackProvider: String?,
    sessionId: String?,
    trackRevision: Long,
    uri: String?,
): PlaybackIdentity.External? {
    if (endpoint.isNullOrBlank() || playbackProvider.isNullOrBlank() ||
        sessionId.isNullOrBlank() || uri.isNullOrBlank()
    ) return null
    val name = try {
        ObjectName(endpoint)
    } catch (_: MalformedObjectNameException) {
        return null
    }
    if (name.isPattern) return null
    return PlaybackIdentity.External(name, playbackProvider, sessionId, trackRevision, uri)
}
