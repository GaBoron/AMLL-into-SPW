package io.github.gaboron.amllspw.host

import io.github.gaboron.spwhooks.HookPointCache
import io.github.gaboron.spwhooks.HostArchiveScan
import io.github.gaboron.spwhooks.audio.MixTargets
import io.github.gaboron.spwhooks.lyrics.NativeLyricsTarget
import io.github.gaboron.spwhooks.compose.NativePlayerTarget

import io.github.gaboron.amllspw.diagnostics.AmllLog
import com.xuncorp.spw.workshop.api.*
import com.xuncorp.spw.workshop.api.hook.HookHandle
import androidx.compose.runtime.CompositionLocalProvider
import io.github.gaboron.amllspw.ui.LocalPlayerVisible
import io.github.gaboron.amllspw.interop.TtmlBridge
import io.github.gaboron.amllspw.interop.FooterBridge
import io.github.gaboron.amllspw.interop.CoverBridge

@OptIn(UnstableSpwWorkshopApi::class)
class AmllPlugin(context: PluginContext) : SpwPlugin(context) {
    private var handle: HookHandle? = null
    private var playerHandle: AutoCloseable? = null
    private var mixHandle: AutoCloseable? = null
    private var active: AmllRuntime? = null
    private var bridge: TtmlBridge? = null
    private var footerBridge: FooterBridge? = null
    private var coverBridge: CoverBridge? = null
    private var cleanupFailure: Throwable? = null

    @OptIn(UnstableSpwWorkshopApi::class)
    @Synchronized
    override fun start() {
        if (active != null) return
        val started = System.nanoTime()
        io.github.gaboron.amllspw.core.NativeCore.load()
        AmllLog.start(pluginContext.pluginVersion, pluginContext.spwVersion)
        try {
            install()
            AmllLog.info("插件启动完成 elapsedMs=" + (System.nanoTime() - started) / 1_000_000)
        } catch (failure: Throwable) {
            AmllLog.error("插件启动失败", failure)
            AmllLog.stop()
            runCatching { WorkshopApi.ui.toast("AMLL 启动失败，${DiagnosticActions.HINT}", WorkshopApi.Ui.ToastType.Error) }
            throw failure
        }
    }

    private fun install() {
        check(cleanupFailure == null) { "上次停用未能完整清理，请重启 SPW 后再启用 AMLL into SPW" }
        require(WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM) &&
            WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)) { "请授权修改宿主界面和读取曲库后启用 AMLL into SPW" }
        val config = WorkshopApi.manager.createConfigManager()
        AmllPreferences.configureLog(config.getConfig(AmllPreferences.FILE))
        val hookCache = HookPointCache.forPlugin(pluginContext.pluginId)
        val loader = WorkshopApi::class.java.classLoader
        val hostArchive = NativeLyricsTarget.hostArchive(WorkshopApi::class.java)
        val mixArchive = runCatching { MixTargets.archive(loader) }.getOrNull()
        val scan = HostArchiveScan.create(hostArchive, hookCache)
        val lyricsKey = scan.add(NativeLyricsTarget.scanTarget())
        val playerKey = scan.add(NativePlayerTarget.scanTarget())
        val mixKey = if (mixArchive != null && HostArchiveScan.sameArchive(hostArchive, mixArchive)) {
            scan.add(MixTargets.scanTarget(loader))
        } else null
        val scanResults = scan.execute()
        val target = scanResults.getOrThrow(lyricsKey)
        AmllLog.detail { "已定位原生歌词入口" }
        val created = AmllRuntime(pluginContext.pluginId, AmllPreferences(config))
        try {
            handle = WorkshopApi.hookRegistrar.replaceComposable(target.owner, target.method, target.caller, target.parameters) { call ->
                val arguments = NativeLyricsArguments.read(call.arguments)
                CompositionLocalProvider(LocalPlayerVisible provides rememberPlayerWindowVisible()) {
                    NativeLyricsContent(created, arguments.modifier, true)
                }
            }
            runCatching {
                val mixCachedBefore = mixKey?.let { scanResults.wasCached(it) } ?: false
                val mixHost = mixArchive ?: MixTargets.archive(loader)
                try {
                    val resolvedMix = if (mixKey != null) {
                        scanResults.getOrThrow(mixKey)
                    } else {
                        MixTargets.resolve(mixHost, loader, hookCache)
                    }
                    val mix = NativeMixHooks.fromResolved(resolvedMix)
                    mixHandle = mix
                    mix.install(created)
                } catch (error: Throwable) {
                    if (!mixCachedBefore) throw error
                    val failed = mixHandle
                    mixHandle = null
                    failed?.close()
                    hookCache.invalidate(MixTargets.POINT_ID)
                    val mix = NativeMixHooks.fromResolved(MixTargets.resolve(mixHost, loader, hookCache))
                    mixHandle = mix
                    mix.install(created)
                }
                AmllLog.detail { "混音监听已挂载" }
            }.onFailure {
                val failed = mixHandle
                mixHandle = null
                val previousFailures = it.suppressed.size
                closePluginResources(failed, cause = it)
                if (it.suppressed.size > previousFailures) {
                    cleanupFailure = it.suppressed.last()
                    throw it
                }
                AmllLog.warn("宿主混音动画不可用", it)
            }
            runCatching {
                val cachedBefore = scanResults.wasCached(playerKey)
                try {
                    val player = NativePlayerContent(scanResults.getOrThrow(playerKey))
                    playerHandle = player
                    player.install(created)
                } catch (error: Throwable) {
                    if (!cachedBefore) throw error
                    val failed = playerHandle
                    playerHandle = null
                    failed?.close()
                    hookCache.invalidate(NativePlayerTarget.POINT_ID)
                    val player = NativePlayerContent(NativePlayerTarget.discover(hostArchive, hookCache))
                    playerHandle = player
                    player.install(created)
                }
            }.onFailure {
                val failed = playerHandle
                playerHandle = null
                try {
                    failed?.close()
                } catch (cleanup: Throwable) {
                    cleanupFailure = cleanup
                    it.addSuppressed(cleanup)
                    throw it
                }
                reportMountFailure(created, it)
            }
            active = created
            current = created
            bridge = TtmlBridge(TtmlReceiver(created))
            footerBridge = FooterBridge(created.footerReceiver)
            coverBridge = CoverBridge(created.coverReceiver)
            created.start()
        } catch (e: Throwable) {
            release(created, e)
            throw e
        }
    }

    @Synchronized
    override fun stop() {
        // PF4J may call delete() after unload. An inactive instance must not resolve any more plugin classes.
        val old = active ?: return
        try {
            release(old)
            AmllLog.info("插件已停用")
        } catch (failure: Throwable) {
            AmllLog.error("插件停用失败", failure)
            throw failure
        } finally {
            AmllLog.stop()
        }
    }

    private fun release(runtime: AmllRuntime, failure: Throwable? = null) {
        if (current === runtime) current = null
        active = null
        val resources = arrayOf(runtime, coverBridge, footerBridge, bridge, playerHandle, mixHandle, handle)
        coverBridge = null
        footerBridge = null
        bridge = null
        handle = null
        playerHandle = null
        mixHandle = null
        val previousFailures = failure?.suppressed?.size ?: 0
        try {
            closePluginResources(*resources, cause = failure)
        } catch (error: Throwable) {
            cleanupFailure = error
            throw error
        } finally {
            // An uncertain unhook/unregister must not be followed by a second live session.
            if (failure != null && failure.suppressed.size > previousFailures)
                cleanupFailure = failure.suppressed.last()
        }
    }
    override fun update() = stop()
    override fun delete() = stop()

    companion object {
        @Volatile internal var current: AmllRuntime? = null
            private set
    }
}

/** Detach ownership first and attempt every release, preserving the original startup failure. */
internal fun closePluginResources(vararg resources: AutoCloseable?, cause: Throwable? = null) {
    var failure = cause
    for (resource in resources) {
        try {
            resource?.close()
        } catch (error: Throwable) {
            if (failure == null) failure = error
            else if (failure !== error) failure.addSuppressed(error)
        }
    }
    if (cause == null) failure?.let { throw it }
}

/** PF4J constructs extensions independently; this bridge is active only for the plugin lifetime. */
class AmllPlaybackExtension : PlaybackExtensionPoint {
    override fun onBeforeLoadLyrics(mediaItem: PlaybackExtensionPoint.MediaItem): String? {
        AmllPlugin.current?.trackChanged(mediaItem)
        return null
    }
    override fun onLyricsLinesUpdated(lyricsLines: List<PlaybackExtensionPoint.LyricsLine>) { AmllPlugin.current?.lyricsChanged() }
    override fun onPositionUpdated(position: Long) { AmllPlugin.current?.positionChanged(position) }
    override fun onIsPlayingChanged(isPlaying: Boolean) { AmllPlugin.current?.playingChanged(isPlaying) }
    override fun onSeekTo(position: Long) { AmllPlugin.current?.positionChanged(position, seek = true) }
    override fun onStateChanged(state: PlaybackExtensionPoint.State) {
        if (state in PAUSED_STATES) AmllPlugin.current?.playingChanged(false)
    }

    private companion object {
        val PAUSED_STATES = setOf(
            PlaybackExtensionPoint.State.Idle,
            PlaybackExtensionPoint.State.Ended,
            PlaybackExtensionPoint.State.Buffering,
        )
    }
}
