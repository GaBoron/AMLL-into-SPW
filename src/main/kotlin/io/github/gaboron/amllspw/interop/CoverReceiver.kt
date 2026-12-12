package io.github.gaboron.amllspw.interop

import io.github.gaboron.amllspw.cover.CoverMode
import io.github.gaboron.amllspw.cover.CoverVideo
import java.lang.management.ManagementFactory
import javax.management.MBeanServer
import javax.management.ObjectName
import javax.management.StandardMBean

/** Local video files supplied by another SPW plugin for the currently playing track. */
interface CoverReceiverMBean {
    fun getProtocolVersion(): Int
    fun isActive(): Boolean
    fun submitCover(providerId: String?, trackId: String?, audioPath: String?, videoPath: String?): Boolean
    fun submitCoverWithMode(providerId: String?, trackId: String?, audioPath: String?, videoPath: String?,
        mode: String?): Boolean
    fun clearCover(providerId: String?, trackId: String?, audioPath: String?): Boolean
    fun submitExternalCover(providerId: String?, endpoint: String?, playbackProvider: String?, sessionId: String?,
        trackRevision: Long, uri: String?, videoPath: String?): Boolean
    fun submitExternalCoverWithMode(providerId: String?, endpoint: String?, playbackProvider: String?, sessionId: String?,
        trackRevision: Long, uri: String?, videoPath: String?, mode: String?): Boolean
    fun clearExternalCover(providerId: String?, endpoint: String?, playbackProvider: String?, sessionId: String?,
        trackRevision: Long, uri: String?): Boolean
}

internal class CoverReceiver(
    private val inbox: CoverInbox,
    private val active: () -> Boolean,
    private val changed: () -> Unit,
) : CoverReceiverMBean {
    override fun getProtocolVersion() = 1
    override fun isActive() = active()

    override fun submitCover(providerId: String?, trackId: String?, audioPath: String?, videoPath: String?) =
        submitCoverWithMode(providerId, trackId, audioPath, videoPath, CoverMode.SLEEVE.wireName)

    override fun submitCoverWithMode(providerId: String?, trackId: String?, audioPath: String?, videoPath: String?,
        mode: String?) = submit(providerId, host(trackId, audioPath), videoPath, mode)

    override fun clearCover(providerId: String?, trackId: String?, audioPath: String?) =
        clear(providerId, host(trackId, audioPath))

    override fun submitExternalCover(providerId: String?, endpoint: String?, playbackProvider: String?, sessionId: String?,
        trackRevision: Long, uri: String?, videoPath: String?) =
        submitExternalCoverWithMode(providerId, endpoint, playbackProvider, sessionId, trackRevision, uri,
            videoPath, CoverMode.SLEEVE.wireName)

    override fun submitExternalCoverWithMode(providerId: String?, endpoint: String?, playbackProvider: String?,
        sessionId: String?, trackRevision: Long, uri: String?, videoPath: String?, mode: String?) =
        submit(providerId, external(endpoint, playbackProvider, sessionId, trackRevision, uri), videoPath, mode)

    override fun clearExternalCover(providerId: String?, endpoint: String?, playbackProvider: String?, sessionId: String?,
        trackRevision: Long, uri: String?) =
        clear(providerId, external(endpoint, playbackProvider, sessionId, trackRevision, uri))

    private fun submit(provider: String?, track: PlaybackIdentity?, path: String?, mode: String?): Boolean {
        if (!isActive() || provider == null || !providerId.matches(provider) || track == null || path == null) return false
        val display = CoverMode.entries.find { it.wireName == mode } ?: return false
        val video = runCatching { localMediaPath(path)?.let { CoverVideo.from(it, display) } }.getOrNull() ?: return false
        return inbox.submit(provider, track, video).also { if (it) changed() }
    }

    private fun clear(provider: String?, track: PlaybackIdentity?): Boolean =
        (isActive() && track != null && provider != null && inbox.clear(provider, track)).also { if (it) changed() }

    private fun host(id: String?, audio: String?) =
        if (id != null && audio != null) PlaybackIdentity.Host(TrackIdentity(id, audio)) else null

    private fun external(endpoint: String?, source: String?, session: String?, revision: Long, uri: String?) =
        if (endpoint == null || source == null || session == null || uri == null) null else
            runCatching { PlaybackIdentity.External(ObjectName(endpoint), source, session, revision, uri) }.getOrNull()

    private companion object { val providerId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}") }
}

internal class CoverBridge(endpoint: CoverReceiverMBean,
    private val server: MBeanServer = ManagementFactory.getPlatformMBeanServer()) : AutoCloseable {
    init { server.registerMBean(StandardMBean(endpoint, CoverReceiverMBean::class.java, false), NAME) }

    override fun close() { server.unregisterMBean(NAME) }

    companion object { val NAME = ObjectName("io.github.gaboron.amllspw:type=CoverReceiver,version=1") }
}
