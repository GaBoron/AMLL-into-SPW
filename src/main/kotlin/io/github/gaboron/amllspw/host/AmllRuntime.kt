package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.PluginPermission
import io.github.gaboron.amllspw.cover.AnimatedCoverSource
import io.github.gaboron.amllspw.lyrics.*
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.timeline.LyricLoop
import io.github.gaboron.amllspw.timeline.LyricLoopPlayback
import io.github.gaboron.amllspw.interop.TrackIdentity
import io.github.gaboron.amllspw.interop.localMediaPath
import io.github.gaboron.amllspw.interop.TtmlInbox
import io.github.gaboron.amllspw.interop.FooterInbox
import io.github.gaboron.amllspw.interop.CoverInbox
import io.github.gaboron.amllspw.interop.CoverReceiver
import io.github.gaboron.amllspw.interop.PlaybackIdentity
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.OriginalSettings
import io.github.gaboron.amllspw.ui.MixArtwork
import io.github.gaboron.amllspw.ui.MixPhase
import io.github.gaboron.amllspw.ui.PlayerMix
import io.github.gaboron.amllspw.ui.PlayerStage
import io.github.gaboron.amllspw.poetry.TrackPoems
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** Serial ownership of track selection and lyric IO; UI reads immutable presentations. */
internal class AmllRuntime(val pluginId: String, val preferences: AmllPreferences) : AutoCloseable {
    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "amll-lyrics-io").apply { isDaemon = true } }
    private val seekWorker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "amll-playback-seek").apply { isDaemon = true }
    }
    private val seekRequest = AtomicLong()
    private val mutableLoop = MutableStateFlow<LyricLoop?>(null)
    val lyricLoop = mutableLoop.asStateFlow()
    private var loopTask: ScheduledFuture<*>? = null
    private val nativeEndSeek = NativeEndSeek()
    private val mutablePresentation = MutableStateFlow(LyricsPresentation())
    val presentation = mutablePresentation.asStateFlow()
    @Volatile var playerAvailable = false
    private val original = MutableStateFlow<OriginalSettings?>(
        if (preferences.originalPlayer.value) OriginalSettings() else null,
    )
    val originalSettings = original.asStateFlow()

    private fun syncOriginal() {
        val enabled = preferences.originalPlayer.value
        original.update { current -> if (enabled) current ?: OriginalSettings() else null }
    }

    fun showOriginal(settings: OriginalSettings?) {
        if (!isActive) return
        if (settings != null) {
            if (playerAvailable && preferences.originalPlayer.value) original.value = settings
            return
        }
        savePlayerSetting { preferences.setPlayerStage(PlayerStage.DEFAULT.key) }
    }

    fun setImmersivePlayer(enabled: Boolean) {
        if (isActive) savePlayerSetting { preferences.setImmersivePlayer(enabled) }
    }

    private fun savePlayerSetting(save: () -> Unit) {
        try {
            save()
        } catch (failure: Exception) {
            AmllLog.warn("播放页设置保存失败", failure)
            runCatching {
                WorkshopApi.ui.toast("设置保存失败，${DiagnosticActions.HINT}", WorkshopApi.Ui.ToastType.Warning)
            }
        }
    }
    private val mutableMix = MutableStateFlow<PlayerMix?>(null)
    val mix = mutableMix.asStateFlow()
    private var mixToken: Any? = null
    private var mixSequence = 0L
    private var mixHandoff: Pair<Long, Boolean?>? = null
    val clock = PlaybackClock()
    private val external = ExternalPlaybackClient()
    @Volatile private var externalTrack: ExternalPlayback? = null
    private val together by lazy {
        runCatching { NativeTogetherPlayback(WorkshopApi::class.java.classLoader) }
            .onFailure { if (it !is ClassNotFoundException) AmllLog.warn("一起听接口不可用", it) }
            .getOrNull()
    }
    // A listener can be waiting for the first track. Ignore local callbacks in that gap too.
    @Volatile private var listener: NativeTogetherPlayback? = null
    private var togetherFrame: TogetherFrame? = null
    private var togetherArtworkRevision = 0L
    private val local = LocalLyricsReader()
    private val externalArtwork = ExternalArtworkLoader()
    private val covers = CoverPaletteReader { id ->
        val track = externalTrack?.takeIf { it.artworkKey == id }
        val frame = togetherFrame
        when {
            track != null -> externalArtwork.load(track.artworkKey, track.coverUrl)
            frame != null && id == artworkKey(frame.media) -> CompletableFuture.completedFuture(frame.cover)
            else -> WorkshopApi.library.getCoverById(id)
        }
    }
    private val hostLyrics = HostLyricsAdapter()
    private val spwLyrics = SpwLyricsClient()
    private var spwLyricsVersion: SpwLyricsVersion? = null
    private val hostLyricsAvailability = HostLyricsAvailability()
    private val languageReader = AudioLanguageReader()
    private var audioLanguages: List<String> = emptyList()
    private val inbox = TtmlInbox()
    private val footerInbox = FooterInbox(::currentPlaybackIdentity)
    val footerReceiver = FooterReceiver(footerInbox, { isActive }, { enqueue(::refreshFooter) })
    private val coverInbox = CoverInbox(::currentPlaybackIdentity)
    val coverReceiver = CoverReceiver(coverInbox, { isActive }, { enqueue(::refreshAnimatedCover) })
    private val poems = TrackPoems()
    private var localDocument: LyricDocument? = null
    @Volatile private var closed = false
    val isActive: Boolean get() = !closed && runCatching {
        WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM) &&
            WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)
    }.getOrDefault(false)
    private var key = ""
    private var initialized = false
    private var selectedMedia: PlaybackExtensionPoint.MediaItem? = null

    fun start() {
        preferences.onAnnotationChange = ::lyricsChanged
        preferences.onOriginalChange = ::syncOriginal
        syncOriginal()
        // Some lyric-provider plugins short-circuit the before-load extension chain.
        // Poll track identity in the background so raw TTML still takes precedence in that case.
        enqueue(::pollPlayback)
    }

    private fun pollPlayback() {
        if (closed) return
        runCatching {
            if (!updateTogether()) {
                external.poll(externalTrack) { updatePlayback(it) }
                if (externalTrack == null) {
                    val media = selectedMedia
                    if (media != null && currentIdentity()?.matches(identityFor(media)) == true) {
                        val latest = spwLyrics.readVersion(identityFor(media))
                        if (latest != spwLyricsVersion) refreshDocument(media, hostUpdated = true)
                    }
                }
            }
        }.onFailure { AmllLog.warn("当前歌曲读取失败", it) }
        // The local decoder callbacks do not follow the listener's playout clock.
        if (!closed) schedule(if (listener != null) 200L else 1_000L, ::pollPlayback)
    }

    private fun updateTogether(forceLyrics: Boolean = false): Boolean {
        val source = together?.takeIf { it.listening() }
        listener = source
        val previous = togetherFrame
        if (source == null) {
            togetherFrame = null
            return false
        }
        if (externalTrack != null) {
            externalTrack = null
            externalArtwork.cancel()
        }
        val frame = source.read()
        togetherFrame = frame
        if (frame == null) {
            if (initialized) clear()
            return true
        }
        // A queue update can supply artwork or lyrics after playback has already started.
        val artworkChanged = frame.artworkChanged(previous)
        if (artworkChanged) togetherArtworkRevision++
        frame.sync(clock)
        select(frame.media, reload = artworkChanged, lyricsUpdated = forceLyrics || frame.spl != previous?.spl)
        return true
    }

    private fun updatePlayback(next: ExternalPlayback?, forceLyrics: Boolean = false) {
        val previous = externalTrack
        externalTrack = next
        if (next == null && previous != null) externalArtwork.cancel()
        val media = currentMediaItem() ?: return clear()
        val changed = next?.identity != previous?.identity
        val artworkChanged = next?.coverUrl != previous?.coverUrl
        val lyricsChanged = next != null && (changed || next.lyrics?.revision != previous?.lyrics?.revision)
        select(media, reload = changed || artworkChanged, lyricsUpdated = forceLyrics || lyricsChanged)
        if (next != null) {
            val trackKey = mediaKey(media)
            clock.sync(trackKey, next.currentPosition(), knownRate = next.playbackSpeed)
            if (changed || previous?.playing != next.playing) clock.playing(trackKey, next.playing)
        }
    }

    fun trackChanged(media: PlaybackExtensionPoint.MediaItem) {
        if (closed || listener != null || external.snapshot() != null) return
        // Begin the artwork request at the before-load notification, ahead of queued lyric IO.
        covers.load(media.id, refresh = true)
        enqueue {
            if (updateTogether()) return@enqueue
            val current = currentMediaItem() ?: return@enqueue clear()
            select(current, reload = current.id == media.id && current.path == media.path)
        }
    }

    fun onMixStart(read: () -> NativeMixStart) = enqueue {
        if (listener != null || externalTrack != null || external.snapshot() != null) return@enqueue
        val event = read()
        val previous = mutablePresentation.value
        // Workshop resolves the same library ID to its own path representation.
        if (event.durationMs <= 0 || event.outgoingId.isBlank() || event.incomingId.isBlank() ||
            event.outgoingId == event.incomingId ||
            previous.trackKey.substringBeforeLast('|') != event.outgoingId || mixToken === event.token) return@enqueue
        AmllLog.detail { "混音开始 durationMs=${event.durationMs}" }
        mixToken = event.token
        mixHandoff = null
        val sequence = ++mixSequence
        mutableMix.value = PlayerMix(sequence, previous.trackKey, event.incomingId,
            MixArtwork(previous.artwork, previous.lyricGlowColor), event.durationMs)
        covers.load(event.incomingId).whenComplete { colors, _ ->
            enqueue {
                val current = mutableMix.value?.takeIf { it.sequence == sequence } ?: return@enqueue
                mutableMix.value = current.copy(incomingArtwork = MixArtwork(colors?.artwork, colors?.glow))
            }
        }
    }

    fun onMixHandoff(token: Any, position: Long, playing: Boolean?) = enqueue {
        val current = mutableMix.value?.takeIf { mixToken === token && it.phase == MixPhase.Started } ?: return@enqueue
        if (listener != null || externalTrack != null || external.snapshot() != null) return@enqueue
        AmllLog.debug { "混音交接 positionMs=$position playing=$playing" }
        mixHandoff = position to playing
        mutableMix.value = current.copy(phase = MixPhase.Handoff)
        hostMediaItem()?.takeIf { it.id == current.incomingId }?.let(::select)
    }

    fun onMixFinish(token: Any) = enqueue {
        val current = mutableMix.value?.takeIf { mixToken === token } ?: return@enqueue
        AmllLog.detail { "混音完成" }
        mutableMix.value = current.copy(phase = MixPhase.Finished)
        mixToken = null
        schedule(1_000L) {
            if (!closed && mutableMix.value?.sequence == current.sequence) clearMix()
        }
    }

    fun onMixCancel(token: Any) = enqueue {
        if (mixToken === token) clearMix()
    }

    fun lyricsChanged() = enqueue {
        // Resolve current identity before associating an unkeyed host lyric callback with a song.
        if (updateTogether(forceLyrics = true)) return@enqueue
        if (externalTrack != null) external.poll(externalTrack) { updatePlayback(it, forceLyrics = true) }
        else select(currentMediaItem() ?: return@enqueue clear(), lyricsUpdated = true)
    }

    fun positionChanged(position: Long, seek: Boolean = false) = enqueue {
        if (listener == null && externalTrack == null && external.snapshot() == null)
            currentIdentity()?.let { clock.sync("${it.id}|${it.path}", position, seek) }
    }
    fun playingChanged(playing: Boolean) = enqueue {
        AmllLog.debug { "宿主播放状态 playing=$playing" }
        if (listener == null && externalTrack == null && external.snapshot() == null)
            currentIdentity()?.let { clock.playing("${it.id}|${it.path}", playing) }
    }

    // Publish the new document under the same lock as selection so a departing canvas
    // cannot install its indices between cancellation and the track change.
    @Synchronized
    private fun publishLyrics(next: LyricsPresentation) {
        if (closed) return
        val current = presentation.value
        if (current.trackKey != next.trackKey || current.document != next.document) clearLoop()
        mutablePresentation.value = next
    }

    @Synchronized
    fun selectLoop(scene: LyricsPresentation, index: Int?) {
        val current = presentation.value
        if (closed || scene.trackKey != current.trackKey || scene.document != current.document) return
        val previous = mutableLoop.value
        clearLoop()
        if (index == null) return
        val loop = previous?.pick(index, scene.document) ?: LyricLoop(index)
        AmllLog.debug { "歌词循环 A=${loop.a} B=${loop.b}" }
        mutableLoop.value = loop
        if (loop.b == null) return

        // Keep looping while the lyrics canvas is hidden. Only a complete pair needs a timer.
        val playback = LyricLoopPlayback(loop, scene.document)
        val track = scene.trackKey
        loopTask = seekWorker.scheduleWithFixedDelay({
            val latest = presentation.value
            if (!closed && original.value == null && latest.trackKey == track && mutableLoop.value === loop) {
                val target = playback.target(clock.sample(track), latest.offsetMs, latest.durationMs)
                if (target != null && !performSeek(track, target, loop)) {
                    synchronized(this) { if (mutableLoop.value === loop) clearLoop() }
                }
            }
        }, 0, 16, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun clearLoop() {
        mutableLoop.value = null
        loopTask?.cancel(false)
        loopTask = null
    }

    fun seekTo(trackKey: String, position: Long) {
        if (closed || trackKey.isEmpty() || presentation.value.trackKey != trackKey) return
        val request = seekRequest.incrementAndGet()
        try {
            seekWorker.execute {
                // A native seek can wait for the audio engine. Keep it off the UI thread
                // and skip queued clicks superseded by a newer target.
                if (!closed && request == seekRequest.get()) {
                    performSeek(trackKey, position)
                }
            }
        } catch (_: RejectedExecutionException) {
            // Plugin shutdown can race with a final UI event.
        }
    }

    private fun performSeek(trackKey: String, position: Long, loop: LyricLoop? = null): Boolean =
        runCatching { seekCurrent(trackKey, position, loop) }.onFailure { error ->
            AmllLog.error("播放跳转失败", error)
            runCatching {
                WorkshopApi.ui.toast("播放跳转失败：${error.message}。${DiagnosticActions.HINT}", WorkshopApi.Ui.ToastType.Warning)
            }
        }.isSuccess

    private fun seekCurrent(trackKey: String, position: Long, loop: LyricLoop?) {
        val current = currentIdentity() ?: return
        if (trackKey != "${current.id}|${current.path}" || presentation.value.trackKey != trackKey) return
        val scene = presentation.value
        val track = externalTrack
        if (scene.trackKey != trackKey || scene.externalPlayback != (track != null)) return
        if (track == null && external.snapshot() != null) return
        if (loop != null && (mutableLoop.value !== loop || original.value != null)) return
        val target = if (track == null) nativeEndSeek.target(trackKey, position, scene.durationMs) ?: return
            else position.coerceAtLeast(0L)
        AmllLog.debug { "跳转 targetMs=$target loop=${loop != null} external=${track != null}" }
        clock.expectSeek(trackKey, target)
        try {
            if (track == null) WorkshopApi.playback.seekTo(target)
            else check(external.seek(track, target)) { "外部音源未接受跳转，请确认当前歌曲与跳转支持。" }
        } catch (error: Throwable) {
            if (track == null) nativeEndSeek.clear()
            clock.cancelExpectedSeek(trackKey, target)
            throw error
        }
    }

    fun nextPoem(trackKey: String) = enqueue {
        val current = mutablePresentation.value
        if (trackKey != current.trackKey || !current.isInstrumental ||
            currentIdentity()?.let { "${it.id}|${it.path}" } != trackKey) return@enqueue
        mutablePresentation.value = current.copy(poem = poems.next(trackKey))
    }

    fun transport(trackKey: String, command: String) = enqueue {
        if (!isActive || presentation.value.trackKey != trackKey ||
            currentIdentity()?.let { "${it.id}|${it.path}" } != trackKey) return@enqueue
        val remote = externalTrack
        if (remote == null && external.snapshot() != null) return@enqueue
        if (remote != null) {
            check(external.transport(remote, command)) { "外部音源未接受播放操作，请在音源插件中操作。" }
        } else when (command) {
            "play" -> WorkshopApi.playback.play()
            "pause" -> WorkshopApi.playback.pause()
            "previous" -> WorkshopApi.playback.previous()
            "next" -> WorkshopApi.playback.next()
        }
    }

    private fun source(key: String) = externalTrack?.takeIf { presentation.value.trackKey == key && "${it.trackId}|" == key }

    fun externalMode(key: String) = source(key)?.mode
    fun hasExternalQueue(key: String) = source(key)?.queueAvailable == true
    fun externalQueue(key: String) = source(key)?.let(external::queue)
    fun externalSpectrum(key: String) = source(key)?.let(external::spectrum)

    fun changeExternalMode(key: String, mode: String) = enqueue {
        val track = source(key)?.takeIf { it.mode != null } ?: return@enqueue
        val value = externalModes.values.indexOf(mode)
        if (value >= 0) check(external.command(track, "mode", value.toLong())) { "音源未接受播放模式切换" }
    }

    fun playExternalEntry(key: String, token: String) = enqueue {
        val track = source(key)?.takeIf { it.queueAvailable } ?: return@enqueue
        if (token == "current") external.seek(track, 0)
        else check(external.command(track, "queue", token.toLong())) { "队列已更新，请重新选择" }
    }

    fun externalVolume(trackKey: String): Float? = externalTrack?.takeIf {
        presentation.value.trackKey == trackKey
    }?.let { it.volumePercent / 100f }

    fun changeVolume(trackKey: String, value: Float, local: (Float) -> Unit) = enqueue {
        if (!value.isFinite() || !isActive || presentation.value.trackKey != trackKey ||
            currentIdentity()?.let { "${it.id}|${it.path}" } != trackKey) return@enqueue
        val level = value.coerceIn(0f, 1f)
        val remote = externalTrack
        if (remote != null) check(external.volume(remote, (level * 100).roundToInt())) {
            "外部音源未接受音量操作"
        } else if (!preferences.options.value.dynamicVolume && external.snapshot() == null) local(level)
    }

    fun localPlayerAction(trackKey: String, action: () -> Unit) = enqueue {
        if (presentation.value.trackKey == trackKey && localPlaybackAvailable() &&
            currentIdentity()?.let { "${it.id}|${it.path}" } == trackKey) action()
    }

    fun localPlaybackAvailable(): Boolean = isActive && externalTrack == null && external.snapshot() == null

    fun receiveTtml(track: TrackIdentity, xml: String, offsetMs: Long): Boolean {
        if (!isActive) return false
        val accepted = inbox.submit(track, xml, offsetMs, ::currentIdentity)
        if (accepted) lyricsChanged()
        return accepted && !closed
    }
    fun clearTtml(track: TrackIdentity): Boolean {
        if (!isActive || currentIdentity()?.matches(track) != true) return false
        return inbox.clear(track).also { if (it) lyricsChanged() }
    }

    fun selectLyrics(track: TrackIdentity, xml: String, offsetMs: Long): Boolean {
        if (!isActive) return false
        val accepted = inbox.select(track, xml, offsetMs, ::currentIdentity)
        if (accepted) lyricsChanged()
        return accepted && !closed
    }

    private fun refreshFooter() {
        val media = selectedMedia ?: return
        val current = mutablePresentation.value
        if (current.trackKey != mediaKey(media)) return
        val footer = footerInbox.current(playbackIdentityFor(media))
        if (!closed && current.footer != footer) mutablePresentation.compareAndSet(current, current.copy(footer = footer))
    }

    private fun refreshAnimatedCover() {
        val media = selectedMedia ?: return
        val current = mutablePresentation.value
        if (current.trackKey != mediaKey(media)) return
        val source = animatedCoverFor(media)
        if (!closed && current.animatedCover != source)
            mutablePresentation.compareAndSet(current, current.copy(animatedCover = source))
    }

    private fun animatedCoverFor(media: PlaybackExtensionPoint.MediaItem): AnimatedCoverSource? {
        val identity = playbackIdentityFor(media)
        val submission = coverInbox.current(identity)
        val audio = (identity as? PlaybackIdentity.Host)?.media?.path?.let(::localMediaPath)
        if (audio == null && submission == null) return null
        return AnimatedCoverSource(audio, submission?.video, submission?.revision ?: 0L)
    }

    private fun currentPlaybackIdentity(): PlaybackIdentity? = runCatching {
        if (closed) return null
        listener?.let { return it.identity()?.let(PlaybackIdentity::Host) }
        external.snapshot()?.identity ?: hostMediaItem()?.let { PlaybackIdentity.Host(hostIdentityFor(it)) }
    }.getOrNull()

    private fun playbackIdentityFor(media: PlaybackExtensionPoint.MediaItem): PlaybackIdentity =
        externalTrack?.identity ?: PlaybackIdentity.Host(hostIdentityFor(media))

    private fun currentIdentity(): TrackIdentity? = runCatching {
        if (closed) return null
        listener?.let { return it.identity() }
        currentMediaItem()?.let(::identityFor)
    }.getOrNull()

    private fun artworkKey(media: PlaybackExtensionPoint.MediaItem): String {
        externalTrack?.let { return it.artworkKey }
        val frame = togetherFrame ?: return media.id
        return if (frame.cover == null) "" else "together:$togetherArtworkRevision:${media.id}"
    }

    private fun select(media: PlaybackExtensionPoint.MediaItem, reload: Boolean = false,
        lyricsUpdated: Boolean = false) {
        val next = mediaKey(media)
        if (mutableMix.value?.contains(next) == false) clearMix()
        if (mutableMix.value?.isIncoming(next) == true) {
            mixHandoff?.let { (position, playing) ->
                // A newer host sample may already have arrived alongside the loaded callback.
                clock.seed(next, position, playing)
                mixHandoff = null
            }
        }
        if (externalTrack == null && clock.playingState(next) == null) {
            clock.seed(next, -1L, WorkshopApi.playback.isPlaying())
        }
        val options = preferences.options.value
        val audio = if (externalTrack == null) localMediaPath(media.path) else null
        val languages = if (options.automaticCantoneseRuby) audio?.let(languageReader::read).orEmpty() else emptyList()
        val metadataChanged = selectedMedia?.let {
            it.title != media.title || it.artist != media.artist || it.album != media.album ||
                it.albumArtist != media.albumArtist || it.duration != media.duration
        } == true
        if (initialized && next == key && !reload && !metadataChanged) {
            if (lyricsUpdated || languages != audioLanguages || hostLyricsAvailability.awaitingConfirmation) {
                audioLanguages = languages
                refreshDocument(media, hostUpdated = lyricsUpdated || externalTrack != null)
            } else refreshFooter()
            return
        }
        audioLanguages = languages
        AmllLog.detail {
            val source = if (externalTrack != null) "external" else if (listener != null) "together" else "host"
            "加载曲目 source=$source reload=$reload metadataChanged=$metadataChanged"
        }
        initialized = true
        key = next
        selectedMedia = media
        val artworkKey = artworkKey(media)
        val artwork = covers.load(artworkKey)
        val ready = artwork.isDone
        val colors = if (ready && !artwork.isCompletedExceptionally) artwork.getNow(null) else null
        val previous = mutablePresentation.value
        val base = if (next == previous.trackKey) previous else {
            hostLyricsAvailability.reset()
            spwLyricsVersion = null
            LyricsPresentation(trackKey = next, loading = true)
        }
        publishLyrics(base.copy(
            title = media.title, artist = media.artist, album = media.album, albumArtist = media.albumArtist,
            durationMs = media.duration.coerceAtLeast(0),
            artwork = colors?.artwork, flowArtwork = colors?.flowArtwork,
            animatedCover = animatedCoverFor(media),
            artworkLoading = !ready, externalPlayback = externalTrack != null,
            transportAvailable = externalTrack?.let(external::supportsTransport) ?: true,
            palette = colors?.palette ?: previous.palette,
            lyricColor = colors?.lyric ?: if (ready) 0xffffffff.toInt() else previous.lyricColor,
            lyricGlowColor = colors?.glow ?: if (ready) 0xffffffff.toInt() else previous.lyricGlowColor,
            footer = footerInbox.current(playbackIdentityFor(media))))
        if (!ready) artwork.thenAccept { loaded -> enqueue { applyCover(media, next, artworkKey, loaded) } }
        val started = System.nanoTime()
        localDocument = audio?.let { path ->
            runCatching { local.readTtml(path) }.onFailure { AmllLog.warn("本地歌词读取失败", it) }.getOrNull()
        }
        AmllLog.debug { "本地歌词 source=${localDocument?.source} elapsedMs=${(System.nanoTime() - started) / 1_000_000}" }
        if (closed) return
        // A fast cover decode can finish while local lyrics are read; publish both together.
        if (!ready && artwork.isDone && !artwork.isCompletedExceptionally) {
            applyCover(media, next, artworkKey, artwork.getNow(null))
        }
        refreshDocument(media, hostUpdated = lyricsUpdated || externalTrack != null)
    }

    private fun applyCover(media: PlaybackExtensionPoint.MediaItem, trackKey: String, artworkKey: String,
        colors: CoverPaletteReader.Colors?) {
        val current = mutablePresentation.value
        if (!closed && current.trackKey == trackKey && key == trackKey && mediaKey(media) == trackKey &&
            artworkKey(media) == artworkKey &&
            currentIdentity()?.matches(identityFor(media)) == true)
            mutablePresentation.value = current.copy(palette = colors?.palette ?: current.palette,
                artwork = colors?.artwork, flowArtwork = colors?.flowArtwork, artworkLoading = false,
                lyricColor = colors?.lyric ?: 0xffffffff.toInt(),
                lyricGlowColor = colors?.glow ?: 0xffffffff.toInt())
    }

    private fun refreshDocument(media: PlaybackExtensionPoint.MediaItem, hostUpdated: Boolean = false) {
        if (mutablePresentation.value.trackKey != mediaKey(media) ||
            currentIdentity()?.matches(identityFor(media)) != true) return
        val options = preferences.options.value
        val started = System.nanoTime()
        val identity = identityFor(media)
        val received = inbox.current(identity)
        val remoteLyrics = externalTrack?.lyrics
        val frame = togetherFrame
        val spwSnapshot = if (externalTrack == null && frame == null) spwLyrics.read(identity) else null
        spwLyricsVersion = spwSnapshot?.version
        val spwResult = if (received?.selected != true && spwSnapshot != null) {
            resolveSpwLyricsDocument(spwSnapshot, media.duration, TtmlReader()::read, hostLyrics::fromSpl)
        } else null
        val native = if (received?.selected == true) {
            received.document
        } else if (spwResult != null) {
            spwResult.document
        } else {
            localDocument ?: received?.document
        }
        val followsHost = externalTrack == null && native == null
        val hostLines = if (followsHost && frame == null) WorkshopApi.playback.getLyricsLines() else null
        val hasSpwLineTypes = hostLines != null && spwSnapshot != null && spwSnapshot.lines.isNotEmpty()
        // The optional Cantonese classifier can reinterpret a host subtitle even before ruby generation.
        val hostCantonese = hostLines != null && options.automaticCantoneseRuby && LyricEngine.isCantonese(audioLanguages)
        val hostBase = when {
            externalTrack != null -> externalDocument(remoteLyrics, media.duration)
            native != null -> native
            frame != null -> hostLyrics.fromSpl(frame.spl.orEmpty(), media.duration)
            else -> hostLyrics.convert(checkNotNull(hostLines), cantonese = hostCantonese, splitSecondary = !hasSpwLineTypes)
        }
        val current = mutablePresentation.value
        if (followsHost) {
            if (!hostLyricsAvailability.canPublish(hostBase, current.isInstrumental)) return
        } else hostLyricsAvailability.reset()
        // Prefer SPW Lyrics' structured line types before running local heuristic splitting.
        val classified = if (hasSpwLineTypes) {
            val applied = applySpwLyricsLineTypes(hostBase, checkNotNull(spwSnapshot))
            val unmatched = applied.document.lines.indices.filter {
                it !in applied.matchedIndices &&
                    applied.document.lines[it].translation.isNotBlank() &&
                    applied.document.lines[it].romanization.isBlank()
            }
            if (unmatched.isEmpty()) {
                applied.document
            } else {
                val splitUnmatched = LyricEngine.split(unmatched.map { applied.document.lines[it] }, hostCantonese)
                val merged = applied.document.lines.toMutableList()
                unmatched.forEachIndexed { offset, lineIndex -> merged[lineIndex] = splitUnmatched[offset] }
                applied.document.copy(lines = merged)
            }
        } else hostBase
        val audio = if (externalTrack == null) localMediaPath(media.path) else null
        val languages = when {
            options.automaticCantoneseRuby -> audioLanguages
            audio != null && classified.lines.any { it.romanization.isNotBlank() && it.romanizationSyllables.isEmpty() } ->
                languageReader.read(audio)
            else -> emptyList()
        }
        val document = LyricEngine.prepare(
            classified,
            options.automaticVocalRoles,
            options.japaneseRubyMode.showRoman,
            options.automaticCantoneseRuby,
            options.automaticKoreanRuby,
            languages,
            furigana = options.japaneseRubyMode.showFurigana,
        )
        val fromSpwLyrics = spwResult != null && native === spwResult.document
        val offset = remoteLyrics?.offsetMs
            ?: if (fromSpwLyrics) spwResult.offsetMs
            else if (native != null && native === received?.document) received.offsetMs
            else 0L
        if (!closed && currentIdentity()?.matches(identityFor(media)) == true) {
            val next = current.copy(
                document = document,
                authoredDocument = classified,
                offsetMs = offset,
                footer = footerInbox.current(playbackIdentityFor(media)),
                loading = resolveLyricsLoading(
                    followsHost = followsHost,
                    document = document,
                    currentLoading = current.loading,
                    hostUpdated = hostUpdated,
                    spwSnapshot = spwSnapshot,
                    fromSpwLyrics = fromSpwLyrics,
                ),
            )
            AmllLog.detail { "更新歌词 source=${document.source} lines=${document.lines.size} loading=${next.loading}" }
            AmllLog.debug { "歌词处理 offsetMs=$offset hostUpdated=$hostUpdated elapsedMs=${(System.nanoTime() - started) / 1_000_000}" }
            publishLyrics(next.copy(poem = if (next.isInstrumental) poems.forTrack(key) else null))
        }
    }
    private fun currentMediaItem(): PlaybackExtensionPoint.MediaItem? = externalTrack?.let {
        PlaybackExtensionPoint.MediaItem(it.title, it.artist, it.album, "", "", id = it.uri, duration = it.durationMs)
    } ?: hostMediaItem()

    private fun hostMediaItem(): PlaybackExtensionPoint.MediaItem? = WorkshopApi.playback.getCurrentMediaItem()?.takeIf {
        it.id.isNotBlank() || it.path.isNotBlank() || it.title.isNotBlank() || it.artist.isNotBlank() || it.album.isNotBlank()
    }

    private fun identityFor(media: PlaybackExtensionPoint.MediaItem): TrackIdentity = externalTrack
        ?.takeIf { it.uri == media.id }?.let { TrackIdentity(it.trackId, "") }
        ?: hostIdentityFor(media)

    private fun hostIdentityFor(media: PlaybackExtensionPoint.MediaItem): TrackIdentity =
        TrackIdentity(media.id.ifBlank {
            if (media.path.isNotBlank()) "" else "host:" +
                listOf(media.title, media.artist, media.album, media.duration.toString())
                    .joinToString("") { "${it.length}:$it" }
        }, media.path)

    private fun mediaKey(media: PlaybackExtensionPoint.MediaItem): String = identityFor(media).let { "${it.id}|${it.path}" }

    private fun externalDocument(lyrics: ExternalLyrics?, durationMs: Long): LyricDocument {
        if (lyrics == null || lyrics.format == "empty") return LyricDocument.EMPTY
        if (lyrics.format == "ttml") TtmlReader().read(lyrics.content)?.let { return it }
        return hostLyrics.fromSpl(lyrics.spl, durationMs)
    }
    private fun clear() {
        clearMix()
        key = ""; initialized = false; localDocument = null; inbox.close()
        selectedMedia = null
        hostLyricsAvailability.reset()
        spwLyricsVersion = null
        audioLanguages = emptyList()
        footerInbox.current(null)
        coverInbox.current(null)
        if (currentIdentity() == null) clock.clear()
        publishLyrics(LyricsPresentation())
    }
    private fun clearMix() {
        mixToken = null
        mixHandoff = null
        mutableMix.value = null
    }
    private fun enqueue(action: () -> Unit) {
        if (closed) return
        try {
            worker.execute {
                if (!closed) runCatching(action).onFailure {
                    if (!closed) AmllLog.error("播放任务执行失败", it)
                }
            }
        } catch (failure: RejectedExecutionException) {
            if (!closed) AmllLog.error("播放任务提交失败", failure)
        }
    }
    private fun schedule(delayMs: Long, action: () -> Unit) {
        if (closed) return
        try {
            worker.schedule({
                if (!closed) runCatching(action).onFailure {
                    if (!closed) AmllLog.error("定时任务执行失败", it)
                }
            }, delayMs, TimeUnit.MILLISECONDS)
        } catch (failure: RejectedExecutionException) {
            if (!closed) AmllLog.error("定时任务提交失败", failure)
        }
    }
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        clearLoop()
        preferences.onAnnotationChange = null
        preferences.onOriginalChange = null
        mutableMix.value = null
        mutablePresentation.value = LyricsPresentation()
        closePluginResources(AutoCloseable { seekWorker.shutdownNow() }, AutoCloseable { worker.shutdownNow() },
            clock, externalArtwork, covers, poems,
            AutoCloseable { inbox.close() }, footerInbox, coverInbox, preferences)
    }
}

/**
 * Determines whether lyrics should remain in the loading state after refreshing a document.
 * An explicit completed `empty` snapshot from SPW Lyrics (`updating == false`) clears loading
 * immediately even when no subsequent host callback arrives, allowing instrumental mode and poems.
 */
internal fun resolveLyricsLoading(
    followsHost: Boolean,
    document: LyricDocument,
    currentLoading: Boolean,
    hostUpdated: Boolean,
    spwSnapshot: SpwLyricsSnapshot? = null,
    fromSpwLyrics: Boolean = false,
): Boolean {
    if (document.lines.isNotEmpty() || !currentLoading || followsHost) return false
    if (fromSpwLyrics) return spwSnapshot?.updating == true
    return !hostUpdated
}
