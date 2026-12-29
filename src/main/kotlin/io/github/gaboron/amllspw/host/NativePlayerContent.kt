@file:OptIn(androidx.compose.runtime.InternalComposeApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.host

import io.github.gaboron.spwhooks.Members
import io.github.gaboron.spwhooks.compose.NativePlayerTarget
import io.github.gaboron.spwhooks.navigation.NativeNavigation

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookHandle
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.moriafly.salt.ui.BottomSheetState
import com.moriafly.salt.ui.Icon
import com.moriafly.salt.ui.UnstableSaltUiApi
import io.github.gaboron.amllspw.interop.RebuiltPlayerBridge
import io.github.gaboron.amllspw.interop.PlayerExtensionClient
import io.github.gaboron.amllspw.interop.localMediaPath
import io.github.gaboron.amllspw.cover.AnimatedCoverSource
import io.github.gaboron.amllspw.cover.findCoverPoster
import io.github.gaboron.amllspw.ui.CoverPreview
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.PlayerMix
import io.github.gaboron.amllspw.ui.OriginalSettings
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.forSession
import io.github.gaboron.amllspw.ui.rememberCoverPreview
import io.github.gaboron.amllspw.ui.PlayerPage
import io.github.gaboron.amllspw.ui.PlayerLyricVisibility
import io.github.gaboron.amllspw.ui.rememberPlayerLyricVisibility
import io.github.gaboron.amllspw.ui.WindowPlayerMountDecision
import io.github.gaboron.amllspw.ui.WindowPlayerMountStatus
import io.github.gaboron.amllspw.ui.WindowPlayerPage
import io.github.gaboron.amllspw.ui.PlayerExtensionButtons
import io.github.gaboron.amllspw.ui.PlayerMediaButton
import io.github.gaboron.amllspw.ui.LocalPlayerGlassDark
import io.github.gaboron.amllspw.ui.LocalHdrVisible
import io.github.gaboron.amllspw.ui.ArtworkFlowRenderer
import io.github.gaboron.amllspw.ui.immersivePlayerShader
import io.github.gaboron.amllspw.ui.immersiveRevealShader
import io.github.gaboron.amllspw.ui.playerWindowWarmup
import io.github.gaboron.amllspw.ui.preloadPlayerIcons
import java.lang.reflect.Method
import java.lang.StackWalker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.TimeUnit

/** Keep startup rebuild state synchronous and isolate optional warmup failures from preference collection. */
internal fun startPlayerPreferenceScope(
    options: StateFlow<RenderOptions>,
    originalSettings: StateFlow<OriginalSettings?>,
    onRebuildPage: (Boolean) -> Unit,
    warmup: suspend CoroutineScope.() -> Unit,
    onWarmupFailure: (Throwable) -> Unit,
): CoroutineScope {
    onRebuildPage(options.value.forSession(originalSettings.value).rebuildPlayerPage)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    scope.launch {
        options.combine(originalSettings, RenderOptions::forSession)
            .collect { onRebuildPage(it.rebuildPlayerPage) }
    }
    scope.launch {
        try {
            warmup()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            onWarmupFailure(failure)
        }
    }
    return scope
}

private fun formatMountBounds(rect: IntRect): String =
    "[${rect.left},${rect.top}..${rect.right},${rect.bottom}](${rect.width}x${rect.height})"

@Composable
internal fun NativeFullscreenIcon(painter: Painter, description: String?, modifier: Modifier, hostTint: Color,
    darkBackground: Boolean?) {
    val tint = when (darkBackground) {
        true -> Color.White.copy(alpha = hostTint.alpha)
        false -> Color.Black.copy(alpha = hostTint.alpha)
        null -> hostTint
    }
    Icon(painter, description, modifier, tint)
}

/** Keeps the host theme provider while selecting either its original content or the rebuilt page. */
@OptIn(UnstableSpwWorkshopApi::class, UnstableSaltUiApi::class)
internal class NativePlayerContent(val target: NativePlayerTarget,
    private val loader: ClassLoader = WorkshopApi::class.java.classLoader) : AutoCloseable {
    private fun method(member: NativePlayerTarget.Member) =
        Members.method(loader, member.owner, member.name, member.descriptor)

    private val original = method(target.page)
    private val theme = method(target.theme)
    private val queue = runCatching { NativePlayerQueue(loader) }.onFailure { error ->
        AmllLog.warn("播放列表不可用", error)
    }.getOrNull()
    private val moreMenu = target.moreMenu?.let { menu ->
        runCatching { NativeMoreMenu(menu, loader, ::method) }.onFailure { error ->
            AmllLog.warn("播放器更多菜单不可用", error)
        }.getOrNull()
    }
    private val chrome = target.chrome.associateWith { method(it.member) }
    @Suppress("UNCHECKED_CAST")
    private val sheetLocal = method(target.sheetLocal).invoke(null) as CompositionLocal<Any>
    private val sheetExpanded = method(target.sheetExpanded)
    private val sheetBottom = method(target.sheetBottom)
    private val sheetProgress = method(target.sheetProgress)
    private val actions = runCatching { NativePlayerActions(loader) }.getOrNull()
    private val extensions = PlayerExtensionClient()
    private val spectrum = runCatching { NativePlayerSpectrum(loader, extensions) }.onFailure {
        AmllLog.warn("播放频谱不可用", it)
    }.getOrNull()
    private val handles = mutableListOf<HookHandle>()
    private val callStack = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
    private var ownsPointer by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var rebuildPage by mutableStateOf(false)
    private class MountedPlayer(val sheet: Any, val window: WindowInfo) {
        var darkBackground by mutableStateOf(true)
    }
    private var windowPlayer by mutableStateOf<MountedPlayer?>(null)
    private var preferenceScope: CoroutineScope? = null
    private var pageBridge: RebuiltPlayerBridge? = null

    private val activation = PlayerActivation()
    private var disposed = false

    /** SPW starts the plugin before dismissing EnableMod. Observe without replacing the host layout. */
    @Synchronized
    fun install(runtime: AmllRuntime) {
        check(handles.isEmpty() && preferenceScope == null)
        val registrar = WorkshopApi.hookRegistrar
        val navigation = runCatching { NativeNavigation(loader) }.getOrNull()
        val mount = target.windowPlayerMount
        val scaffold = mount.scaffold
        handles += registrar.afterComposable(scaffold.owner.replace('/', '.'), scaffold.name,
            mount.caller.owner.replace('/', '.'), scaffold.parameters) {
            if (ready) {
                WindowContent(runtime)
            } else {
                val locals = currentComposer.currentCompositionLocalMap
                val enabling = navigation != null && runCatching {
                    navigation.enabling(locals[navigation.localNavigator])
                }.getOrDefault(false)
                activation.AfterConfirmation(enabling) {
                    finishInstall(runtime, registrar)
                }
            }
        }
    }

    @Synchronized
    private fun finishInstall(runtime: AmllRuntime, registrar: HookRegistrar) {
        if (handles.isEmpty()) return
        try {
            installPlayer(runtime, registrar)
            runtime.playerAvailable = true
            AmllLog.detail { "播放页入口已挂载" }
        } catch (failure: Throwable) {
            runCatching { close() }.onFailure { failure.addSuppressed(it) }
            reportMountFailure(runtime, failure)
        }
    }

    private fun installPlayer(runtime: AmllRuntime, registrar: HookRegistrar) {
        // The material getter reads snapshot state without entering a composition.
        // Initialize synchronously so hooks never observe a false startup gap, and keep optional warmup isolated.
        preferenceScope = startPlayerPreferenceScope(
            options = runtime.preferences.options,
            originalSettings = runtime.originalSettings,
            onRebuildPage = { rebuildPage = it },
            warmup = {
                // Let the host finish its initial composition before optional rendering work.
                delay(400)
                runtime.preferences.options.combine(runtime.originalSettings, RenderOptions::forSession)
                    .first { it.rebuildPlayerPage }
                preloadPlayerIcons { ensureActive() }
                ArtworkFlowRenderer.shader.preload()
                ensureActive()
                playerWindowWarmup.preload()
                ensureActive()
                runtime.preferences.options.first { it.rebuildPlayerPage && it.immersiveCover }
                immersivePlayerShader.preload()
                ensureActive()
                immersiveRevealShader.preload()
            },
            onWarmupFailure = { AmllLog.warn("播放页预热失败", it) },
        )
        for ((layer, originalLayer) in chrome) {
            handles += registrar.replaceComposable(layer.member.owner.replace('/', '.'),
                layer.member.name, layer.caller.replace('/', '.'), layer.member.parameters) { call ->
                Chrome(runtime, originalLayer, call.arguments)
            }
        }
        for (caller in target.captionThemeCallers) {
            runCatching {
                val member = target.theme
                handles += registrar.replaceComposable(member.owner.replace('/', '.'),
                    member.name, caller.owner.replace('/', '.'), member.parameters) { call ->
                    CaptionTheme(runtime, call.arguments)
                }
            }.onFailure { AmllLog.warn("无法接管播放页顶部按钮配色", it) }
        }
        target.fullscreenCaption?.let { fullscreen ->
            runCatching {
                val icon = fullscreen.icon
                handles += registrar.replaceComposable(icon.owner.replace('/', '.'), icon.name,
                    fullscreen.caller.owner.replace('/', '.'), icon.parameters) { call ->
                    FullscreenIcon(runtime, call.arguments)
                }
            }.onFailure { AmllLog.warn("无法接管全屏按钮配色", it) }
        }
        // Workshop rejects ordinary method hooks on composables. Override the native
        // material-mode getter so the host keeps its layout and content composition intact.
        handles += registrar.hookMethod(target.glassEnabled.owner.replace('/', '.'),
            target.glassEnabled.name, emptyList()) {
            before { call ->
                if (hideGlass(runtime) && isHostCallSite(target.glassEnabled) { it == target.glassCaller }) call.setResult(false)
            }
        }
        target.pointerSetting?.takeIf { actions != null }?.let { pointer ->
            runCatching {
                handles += registrar.hookMethod(pointer.getter.owner.replace('/', '.'),
                    pointer.getter.name, emptyList()) {
                    before { call ->
                        // The setting UI and the rebuilt page still see the real preference.
                        if (rebuilding(runtime) && windowPlayer != null &&
                            isHostCallSite(pointer.getter) { it in pointer.callers })
                            call.setResult(false)
                    }
                }
                ownsPointer = true
            }.onFailure { AmllLog.warn("无法接管播放页鼠标隐藏", it) }
        }
        handles += registrar.replaceComposable(target.page.owner.replace('/', '.'),
            target.page.name, target.caller.replace('/', '.'), target.parameters) { call ->
            Content(runtime, call.arguments)
        }
        ready = true
        pageBridge = runCatching {
            RebuiltPlayerBridge(active = { rebuilding(runtime) && windowPlayer != null && runtime.originalSettings.value == null })
        }.onFailure {
            AmllLog.warn("播放页联动接口不可用", it)
        }.getOrNull()
    }

    @Synchronized
    override fun close() {
        activation.close()
        if (disposed) return
        disposed = true
        ready = false
        ownsPointer = false
        preferenceScope?.cancel()
        preferenceScope = null
        windowPlayer = null
        val old = handles.asReversed().toTypedArray()
        handles.clear()
        val bridge = pageBridge
        pageBridge = null
        closePluginResources(actions?.dynamicVolume, bridge, *old, spectrum)
    }

    private fun rebuilding(runtime: AmllRuntime): Boolean = ready && rebuildPage && runtime.isActive

    private fun hideGlass(runtime: AmllRuntime): Boolean = rebuilding(runtime) &&
        windowPlayer?.sheet?.let { sheetExpanded.invoke(it) == true || reveal(it) > 0f } == true

    private fun reveal(state: Any): Float {
        val bottom = sheetBottom.invoke(state) as BottomSheetState
        if (bottom.isFullyExpanded) return 1f
        return (sheetProgress.invoke(bottom) as Number).toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 1f)
            ?: if (sheetExpanded.invoke(state) == true) 1f else 0f
    }

    /** Restrict getter overrides to the verified host UI call sites. */
    private fun isHostCallSite(getter: NativePlayerTarget.Member, caller: (NativePlayerTarget.Member) -> Boolean): Boolean =
        callStack.walk { frames ->
            val stack = frames.iterator()
            val getterClass = getter.owner.replace('/', '.')
            while (stack.hasNext()) {
                val frame = stack.next()
                if (frame.className == getterClass && frame.methodName == getter.name && frame.descriptor == getter.descriptor) {
                    return@walk stack.hasNext() && stack.next().let {
                        caller(NativePlayerTarget.Member(it.className.replace('.', '/'), it.methodName, it.descriptor))
                    }
                }
            }
            false
        }

    @Composable
    private fun Chrome(runtime: AmllRuntime, original: Method, arguments: List<Any?>) {
        val flags = List(original.parameterCount - arguments.size - 1) { 0 }
        if (rebuilding(runtime)) {
            val state = currentComposer.consume(sheetLocal)
            if (windowPlayer?.sheet === state && (sheetExpanded.invoke(state) == true || reveal(state) == 1f)) return
        }
        // Keep the host's BoxScope alignment when restoring its mini player.
        original.invoke(null, *(arguments + currentComposer + flags).toTypedArray())
    }

    @Composable
    private fun CaptionTheme(runtime: AmllRuntime, arguments: List<Any?>) {
        val dark = captionDark(runtime) ?: arguments[0] as Boolean
        theme.invoke(null, dark, arguments[1], currentComposer, 0)
    }

    @Composable
    private fun FullscreenIcon(runtime: AmllRuntime, arguments: List<Any?>) {
        NativeFullscreenIcon(arguments[0] as Painter, arguments[1] as String?, arguments[2] as Modifier,
            Color((arguments[3] as Long).toULong()), captionDark(runtime))
    }

    @Composable
    private fun captionDark(runtime: AmllRuntime): Boolean? {
        val window = LocalWindowInfo.current
        val player = windowPlayer
        return if (player != null && player.window === window && rebuilding(runtime) &&
            sheetExpanded.invoke(player.sheet) == true) player.darkBackground else null
    }

    @Composable
    fun Content(runtime: AmllRuntime, arguments: List<Any?>) {
        if (rebuilding(runtime)) {
            if (windowPlayer?.sheet === currentComposer.consume(sheetLocal)) {
                // Keep the scaffold measured without drawing a second playback page.
                Spacer(Modifier.fillMaxSize())
                return
            }
        }
        // The stock sheet can stay composed below the fold while only the mini player is visible.
        val sheet = currentComposer.consume(sheetLocal)
        val expanded = runCatching { sheetExpanded.invoke(sheet) == true }.getOrDefault(false)
        CompositionLocalProvider(LocalHdrVisible provides expanded) {
            original.invoke(null, *(arguments + currentComposer + listOf(0, 0)).toTypedArray())
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun WindowContent(runtime: AmllRuntime) {
        if (!rebuilding(runtime)) return
        val ordinary by runtime.preferences.options.collectAsState()
        val session by runtime.originalSettings.collectAsState()
        val options = remember(ordinary, session) { ordinary.forSession(session) }
        val state = currentComposer.consume(sheetLocal)
        val expanded = sheetExpanded.invoke(state) == true
        val window = LocalWindowInfo.current
        val awtWindow = LocalAwtWindow.current
        val visible = rememberPlayerWindowVisible()
        val presentation by runtime.presentation.collectAsState()
        val mix by runtime.mix.collectAsState()
        // Draw beside the scaffold in its full-window Box, below the host's title bar.
        key(state) {
            // A visible mini player can preload the poster for the next expansion.
            val cover = rememberCoverPreview(presentation.trackKey,
                presentation.animatedCover.takeIf { options.animatedCover }, expanded, visible)
            val incoming = rememberMixCover(mix?.takeIf { session == null && options.animatedCover && options.effectiveCoverMotion }, visible)
            val mounted = windowPlayer?.takeIf { it.sheet === state }
            val ordinaryVisibility = rememberPlayerLyricVisibility(presentation, ordinary)
            val lyricVisibility = if (session == null) ordinaryVisibility else
                rememberPlayerLyricVisibility(presentation, options)
            // The window fade would blend the finished binary page back into the host UI.
            WindowPlayerPage(expanded, !options.effectivePlayerUiMotion || options.badApple, window.containerSize, mounted != null,
                onMount = { windowPlayer = MountedPlayer(state, window) },
                onUnmount = { if (windowPlayer?.sheet === state) windowPlayer = null },
                windowVisible = visible,
                onClosed = ordinaryVisibility::reset,
                fallbackFrameInsets = { WindowsPlayerOcclusion.maximizedFrameInsets(awtWindow) },
                onMountDecision = ::logMountDecision) { interactive ->
                if (mounted != null) PlayerTheme {
                    RebuiltPage(runtime, interactive, presentation, options, mix, cover, incoming, lyricVisibility) { dark ->
                        mounted.darkBackground = dark
                    }
                }
            }
        }
    }

    private fun logMountDecision(decision: WindowPlayerMountDecision) {
        val actual = formatMountBounds(decision.actual)
        val expected = formatMountBounds(decision.expected)
        if (decision.status == WindowPlayerMountStatus.MOUNTED) {
            AmllLog.detail { "播放页已挂载 actual=$actual expected=$expected fallback=${decision.usedFallbackInsets}" }
        } else {
            AmllLog.info("播放页暂不挂载，保留原版页面 actual=$actual expected=$expected fallback=${decision.usedFallbackInsets}")
        }
    }

    @Composable
    private fun rememberMixCover(mix: PlayerMix?, visible: Boolean): CoverPreview {
        if (mix == null) return CoverPreview.Unavailable
        var preview by remember(mix.sequence) { mutableStateOf<CoverPreview>(CoverPreview.Loading) }
        LaunchedEffect(mix.sequence, visible) {
            if (!visible || preview != CoverPreview.Loading) return@LaunchedEffect
            val audio = runInterruptible(Dispatchers.IO) {
                runCatching { WorkshopApi.library.getTrackById(mix.incomingId).toCompletableFuture().get(1L, TimeUnit.SECONDS) }
                    .getOrNull()?.path?.let(::localMediaPath)
            }
            preview = audio?.let { findCoverPoster(AnimatedCoverSource(it, null, 0L)) }
                ?.let(CoverPreview::Ready) ?: CoverPreview.Unavailable
        }
        return preview
    }

    @Composable
    private fun PlayerTheme(content: @Composable () -> Unit) {
        val themed: @Composable () -> Unit = { CompositionLocalProvider(LocalPlayerGlassDark provides true, content = content) }
        // The native PlayerScreen always uses the dark Salt theme for its controls.
        theme.invoke(null, true, themed, currentComposer, 0)
    }

    @Composable
    private fun rememberTogetherAction(): (() -> Unit)? {
        val locals = currentComposer.currentCompositionLocalMap
        return remember(loader, locals) {
            runCatching {
                val navigation = NativeNavigation(loader)
                val open = navigation.togetherSheet(locals[navigation.localNavigator])
                val action: () -> Unit = {
                    runCatching { open() }.onFailure { error ->
                        AmllLog.warn("无法打开一起听弹窗", error)
                        runCatching { WorkshopApi.ui.toast("无法打开一起听弹窗", WorkshopApi.Ui.ToastType.Warning) }
                    }
                }
                action
            }.onFailure { AmllLog.warn("一起听弹窗不可用", it) }.getOrNull()
        }
    }

    @Composable
    private fun RebuiltPage(runtime: AmllRuntime, expanded: Boolean, presentation: LyricsPresentation,
        options: RenderOptions, mix: PlayerMix?, cover: CoverPreview, incoming: CoverPreview,
        lyricVisibility: PlayerLyricVisibility,
        onBackgroundDarkChanged: (Boolean) -> Unit) {
        PlayerPage(presentation, options, Modifier,
            onExitImmersive = { runtime.setImmersivePlayer(false) },
            onOriginalChange = runtime::showOriginal,
            onTogether = if (options.original?.showButtons == true && expanded) rememberTogetherAction() else null,
            pageExpanded = expanded,
            onBackgroundDarkChanged = onBackgroundDarkChanged,
            autoHidePointer = ownsPointer && runCatching { actions?.autoHidePointer() == true }.getOrDefault(false),
            mix = mix,
            coverPreview = cover,
            incomingCoverPreview = incoming,
            lyricsHidden = lyricVisibility.hidden,
            // Together listeners have no local media path. Mixed playback has two sources.
            dynamicVolume = actions?.dynamicVolume.takeIf {
                mix == null && presentation.trackKey.substringAfterLast('|', "").isNotBlank()
            },
            readSpectrum = {
                val sample = runtime.clock.sample(presentation.trackKey)
                if (presentation.externalPlayback && sample.playing == true) {
                    spectrum?.pause()
                    runtime.externalSpectrum(presentation.trackKey)
                } else if (sample.playing == true && (!options.dynamicVolume || actions?.buffering() != true))
                    runCatching { spectrum?.read(sample.positionMs) }.getOrNull()
                else {
                    spectrum?.pause()
                    null
                }
            },
            onSpectrumActive = { spectrum?.activate() },
            onSpectrumIdle = { spectrum?.idle() },
            onPlayback = {
                val sample = runtime.clock.sample(presentation.trackKey)
                val buffering = !presentation.externalPlayback && runCatching { actions?.buffering() == true }.getOrDefault(false)
                if (buffering) sample.copy(playing = null) else sample
            },
            onSeek = { position -> runtime.seekTo(presentation.trackKey, position) },
            onTransport = { runtime.transport(presentation.trackKey, it) },
            readVolume = {
                if (presentation.externalPlayback) runtime.externalVolume(presentation.trackKey)
                else runCatching { actions?.volume() }.getOrNull()
            },
            onVolume = { runtime.changeVolume(presentation.trackKey, it) { value -> actions?.volume(value) } },
            readMode = { if (presentation.externalPlayback) runtime.externalMode(presentation.trackKey) else runCatching { actions?.mode() }.getOrNull() },
            onMode = { mode ->
                if (presentation.externalPlayback) runtime.changeExternalMode(presentation.trackKey, mode)
                else runtime.localPlayerAction(presentation.trackKey) { actions?.mode(mode) }
            },
            pageMenu = { size ->
                val enableImmersive = { runtime.setImmersivePlayer(true) }
                val menu = moreMenu
                if (options.original != null) OriginalMenu(size, options.original, lyricVisibility, enableImmersive, runtime::showOriginal)
                else key(presentation.trackKey) {
                    NativePlayerPopup("更多", "icon_more", size, size * .72f, presentation.trackKey.isNotBlank(),
                        !options.effectivePopupMotion, width = 280.dp, hasSubmenus = true) { state ->
                        if (menu != null) menu.Content(!presentation.externalPlayback, enableImmersive, state::dismiss)
                        else NativeGlassMenu({ immersivePlayerItem(enableImmersive) }, state::dismiss)
                    }
                }
            },
            collectionQueue = { content ->
                val localQueue = queue
                when {
                    presentation.externalPlayback && runtime.hasExternalQueue(presentation.trackKey) ->
                        ExternalQueueContent(runtime, presentation.trackKey, !options.effectivePopupMotion, content)
                    !presentation.externalPlayback && localQueue != null ->
                        NativeQueueContent(localQueue, runtime, !options.effectivePopupMotion, content)
                    else -> content(null, false) {}
                }
            },
            queue = { side, iconSize ->
                val localQueue = queue
                if (presentation.externalPlayback) NativePlayerPopup("播放列表", "queue", side, iconSize,
                    runtime.hasExternalQueue(presentation.trackKey), !options.effectivePopupMotion,
                    width = 480.dp, pinOpeningGlyph = true) {
                    ExternalQueueContent(runtime, presentation.trackKey, !options.effectivePopupMotion)
                }
                else if (localQueue != null) NativePlayerPopup("播放列表", "queue", side, iconSize,
                    !presentation.externalPlayback, !options.effectivePopupMotion, width = 480.dp, pinOpeningGlyph = true) {
                    NativeQueueContent(localQueue, runtime, !options.effectivePopupMotion)
                }
                else PlayerMediaButton("播放列表", "queue", side, iconSize, enabled = false) {}
            },
            cornerControls = { size ->
                val localTrack = presentation.trackKey.takeIf { !presentation.externalPlayback }.orEmpty()
                val context = PlayerExtensionClient.Context(localTrack.substringBeforeLast('|', ""),
                    localTrack.substringAfterLast('|', ""))
                PlayerExtensionButtons(extensions, size, context, !options.effectivePopupMotion)
            },
            lyrics = { NativeLyricsContent(runtime, Modifier.fillMaxSize(), true, options) })
    }
}
