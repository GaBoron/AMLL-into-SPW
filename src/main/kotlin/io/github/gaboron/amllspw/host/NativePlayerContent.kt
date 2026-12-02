@file:OptIn(androidx.compose.runtime.InternalComposeApi::class)
package io.github.gaboron.amllspw.host

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookHandle
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.moriafly.salt.ui.BottomSheetState
import io.github.gaboron.amllspw.interop.RebuiltPlayerBridge
import io.github.gaboron.amllspw.interop.PlayerExtensionClient
import io.github.gaboron.amllspw.ui.PlayerPage
import io.github.gaboron.amllspw.ui.WindowPlayerPage
import io.github.gaboron.amllspw.ui.PlayerExtensionButtons
import io.github.gaboron.amllspw.ui.PlayerMediaButton
import io.github.gaboron.amllspw.ui.LocalPlayerGlassDark
import io.github.gaboron.amllspw.ui.ArtworkFlowRenderer
import io.github.gaboron.amllspw.ui.immersivePlayerShader
import io.github.gaboron.amllspw.ui.monitorPlayerSurface
import io.github.gaboron.amllspw.ui.preloadPlayerIcons
import java.lang.invoke.MethodType
import java.lang.reflect.Method
import java.lang.StackWalker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Keeps the host theme provider while selecting either its original content or the rebuilt page. */
@OptIn(UnstableSpwWorkshopApi::class)
internal class NativePlayerContent(val target: NativePlayerTarget,
    private val loader: ClassLoader = WorkshopApi::class.java.classLoader) : AutoCloseable {
    private fun method(member: NativePlayerTarget.Member): Method {
        val type = MethodType.fromMethodDescriptorString(member.descriptor, loader)
        return Class.forName(member.owner.replace('/', '.'), false, loader)
            .getDeclaredMethod(member.name, *type.parameterArray()).also { check(it.trySetAccessible()) }
    }
    private val original = method(target.page)
    private val theme = method(target.theme)
    private val queue = target.queue?.let { runCatching { method(it) }.onFailure { error ->
        System.err.println("AMLL: 播放列表不可用：${error.message}")
    }.getOrNull() }
    private val moreMenu = target.moreMenu?.let { menu ->
        runCatching { NativeMoreMenu(menu, loader, ::method) }.onFailure { error ->
            System.err.println("AMLL: 播放器更多菜单不可用：${error.message}")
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
        System.err.println("AMLL: 播放频谱不可用：${it.message}")
    }.getOrNull()
    private val handles = mutableListOf<HookHandle>()
    private val callStack = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
    private var ownsPointer by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var rebuildPage by mutableStateOf(false)
    private var sheetState: Any? by mutableStateOf(null)
    private var windowPlayerSheet: Any? by mutableStateOf(null)
    @Volatile private var appliedViewportClip: Boolean? = null
    private var preferenceCollection: Job? = null
    private var pageBridge: RebuiltPlayerBridge? = null

    /** Enable the page and its surrounding layers together, after every hook is installed. */
    fun install(runtime: AmllRuntime) {
        check(handles.isEmpty() && preferenceCollection == null)
        // The material getter reads snapshot state without entering a composition.
        // One owned collector keeps its setting synchronized with the page and native controls.
        preferenceCollection = CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
            launch {
                // Let the host finish its initial composition before optional rendering work.
                delay(400)
                runtime.preferences.options.first { it.rebuildPlayerPage }
                preloadPlayerIcons { ensureActive() }
                ArtworkFlowRenderer.shader.preload()
                runtime.preferences.options.first { it.rebuildPlayerPage && it.immersiveCover }
                immersivePlayerShader.preload()
            }
            runtime.preferences.options.collect { rebuildPage = it.rebuildPlayerPage }
        }
        for ((layer, originalLayer) in chrome) {
            handles += WorkshopApi.hookRegistrar.replaceComposable(layer.member.owner.replace('/', '.'),
                layer.member.name, layer.caller.replace('/', '.'), layer.member.parameters) { call ->
                Chrome(runtime, originalLayer, call.arguments)
            }
        }
        // Workshop rejects ordinary method hooks on composables. Override the native
        // material-mode getter so the host keeps its layout and content composition intact.
        handles += WorkshopApi.hookRegistrar.hookMethod(target.glassEnabled.owner.replace('/', '.'),
            target.glassEnabled.name, emptyList()) {
            before { call ->
                if (hideGlass(runtime) && isHostCallSite(target.glassEnabled) { it == target.glassCaller }) call.setResult(false)
            }
        }
        target.sheetClipLayer?.let { layer ->
            runCatching {
                handles += WorkshopApi.hookRegistrar.hookMethod(layer.owner.replace('/', '.'), layer.name, layer.parameters) {
                    after { call ->
                        if (call.throwable != null || call.isOriginalSkipped) return@after
                        val scope = call.args.getOrNull(1) as? GraphicsLayerScope ?: return@after
                        // The host morph uses mini-player geometry. A fully open sheet uses the viewport.
                        // Let the lambda return normally: this host's advice drops replacement return values.
                        val viewport = rebuilding(runtime) && windowPlayerSheet == null && sheetState?.let {
                            sheetExpanded.invoke(it) == true && reveal(it) == 1f
                        } == true
                        if (viewport) scope.shape = RectangleShape
                        appliedViewportClip = viewport
                    }
                }
            }.onFailure { System.err.println("AMLL: 无法适配播放页外层裁剪：${it.message}") }
        }
        target.pointerSetting?.takeIf { actions != null }?.let { pointer ->
            runCatching {
                handles += WorkshopApi.hookRegistrar.hookMethod(pointer.getter.owner.replace('/', '.'),
                    pointer.getter.name, emptyList()) {
                    before { call ->
                        // The setting UI and the rebuilt page still see the real preference.
                        if (rebuilding(runtime) && isHostCallSite(pointer.getter) { it in pointer.callers })
                            call.setResult(false)
                    }
                }
                ownsPointer = true
            }.onFailure { System.err.println("AMLL: 无法接管播放页鼠标隐藏：${it.message}") }
        }
        handles += WorkshopApi.hookRegistrar.replaceComposable(target.page.owner.replace('/', '.'),
            target.page.name, target.caller.replace('/', '.'), target.parameters) { call ->
            Content(runtime, call.arguments)
        }
        target.windowPlayerMount?.let { mount ->
            runCatching {
                val scaffold = mount.scaffold
                handles += WorkshopApi.hookRegistrar.afterComposable(scaffold.owner.replace('/', '.'), scaffold.name,
                    mount.caller.owner.replace('/', '.'), scaffold.parameters) {
                    WindowContent(runtime)
                }
            }.onFailure { System.err.println("AMLL: 独立播放页挂载不可用：${it.message}") }
        }
        ready = true
        pageBridge = runCatching { RebuiltPlayerBridge(active = { rebuilding(runtime) }) }.onFailure {
            System.err.println("AMLL: 播放页联动接口不可用：" + it.message)
        }.getOrNull()
    }

    override fun close() {
        ready = false
        ownsPointer = false
        preferenceCollection?.cancel()
        preferenceCollection = null
        sheetState = null
        windowPlayerSheet = null
        appliedViewportClip = null
        val old = handles.asReversed().toTypedArray()
        handles.clear()
        val bridge = pageBridge
        pageBridge = null
        closePluginResources(bridge, *old, spectrum)
    }

    private fun rebuilding(runtime: AmllRuntime): Boolean = ready && rebuildPage && runtime.isActive

    @Composable
    private fun hideNativeChrome(runtime: AmllRuntime): Boolean {
        if (!rebuilding(runtime)) return false
        val state = currentComposer.consume(sheetLocal)
        // Capture the state from this window's actual composition, then let the material
        // getter observe the same snapshot-backed expansion state on subsequent rendering.
        SideEffect { sheetState = state }
        return sheetVisible(state)
    }

    private fun hideGlass(runtime: AmllRuntime): Boolean = rebuilding(runtime) &&
        sheetState?.let(::sheetVisible) == true

    // The target switches to collapsed at the start of the slide. Keep one set of
    // page layers until the native sheet actually reaches its collapsed position.
    private fun sheetVisible(state: Any): Boolean = sheetExpanded.invoke(state) == true ||
        (sheetProgress.invoke(sheetBottom.invoke(state)) as Number).toFloat() > 0f

    @OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)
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
        // Read the native snapshot state in composition so collapsing the sheet restores
        // the cover and mini player even when the rebuilt page itself is no longer composed.
        val enabled = rebuilding(runtime)
        val flags = List(original.parameterCount - arguments.size - 1) { 0 }
        if (!enabled) {
            original.invoke(null, *(arguments + currentComposer + flags).toTypedArray())
            return
        }
        val state = currentComposer.consume(sheetLocal)
        SideEffect { sheetState = state }
        val progress = reveal(state)
        // Emit the native nodes directly into their original parent. A wrapper Layout
        // swallows the mini player's BoxScope alignment and moves its capsule to the top.
        // Both native layers leave on the first opening frame and return during closing.
        // Reading the target as well as the position also covers a not-yet-moving sheet.
        if (sheetExpanded.invoke(state) != true && progress < 1f)
            original.invoke(null, *(arguments + currentComposer + flags).toTypedArray())
    }

    @Composable
    fun Content(runtime: AmllRuntime, arguments: List<Any?>) {
        if (!hideNativeChrome(runtime)) {
            original.invoke(null, *(arguments + currentComposer + listOf(0, 0)).toTypedArray())
            return
        }
        val state = currentComposer.consume(sheetLocal)
        if (windowPlayerSheet === state) {
            // Preserve the native sheet's anchors while the sibling draws the visible page.
            Spacer(Modifier.fillMaxSize())
            return
        }
        val progress = reveal(state)
        val expanded = sheetExpanded.invoke(state) == true
        // PlayerScreen receives the sheet's modifier, including the source for the
        // host's window glass. The theme call alone carries neither that source nor its layout.
        val modifier = arguments[3] as Modifier
        PlayerTheme {
            RebuiltPage(runtime, modifier, progress, expanded)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun WindowContent(runtime: AmllRuntime) {
        if (!rebuilding(runtime)) return
        val options by runtime.preferences.options.collectAsState()
        if (!options.windowPlayerPage) return
        val state = currentComposer.consume(sheetLocal)
        val expanded = sheetExpanded.invoke(state) == true
        val windowSize = LocalWindowInfo.current.containerSize
        var laidOutSize by remember(state) { mutableStateOf(IntSize.Zero) }
        // Draw beside the scaffold in its full-window Box, below the host's title bar.
        WindowPlayerPage(expanded, options.reducedMotion, Modifier.onSizeChanged { laidOutSize = it }) { interactive ->
            DisposableEffect(state) {
                onDispose { if (windowPlayerSheet === state) windowPlayerSheet = null }
            }
            var laidOutSize by remember { mutableStateOf(IntSize.Zero) }
            SideEffect {
                // Keep the in-sheet page as a fallback until the sibling has its own viewport.
                if (windowSize.width > 0 && windowSize.height > 0 &&
                    laidOutSize.width >= windowSize.width - 1 && laidOutSize.height >= windowSize.height - 1) {
                    windowPlayerSheet = state
                } else if (windowPlayerSheet === state) {
                    windowPlayerSheet = null
                }
            }
            PlayerTheme {
                RebuiltPage(runtime, Modifier, 1f, interactive, windowContent = true)
            }
        }
    }

    @Composable
    private fun PlayerTheme(content: @Composable () -> Unit) {
        val themed: @Composable () -> Unit = { CompositionLocalProvider(LocalPlayerGlassDark provides true, content = content) }
        // The native PlayerScreen always uses the dark Salt theme for its controls.
        theme.invoke(null, true, themed, currentComposer, 0)
    }

    @Composable
    private fun RebuiltPage(runtime: AmllRuntime, modifier: Modifier, progress: Float, expanded: Boolean,
        windowContent: Boolean = false) {
        val options by runtime.preferences.options.collectAsState()
        val presentation by runtime.presentation.collectAsState()
        val mix by runtime.mix.collectAsState()
        val hostGlass = remember(modifier) { NativePlayerGlass(modifier) }
        val bypassGlass = options.bypassHostPlayerGlass
        val background = options.playerBackgroundMode.setting
        val directSurface = options.directPlayerSurface || windowContent
        val surface = hostGlass.modifier(bypassGlass).monitorPlayerSurface(
            presentation, mix?.phase, expanded, progress, bypassGlass, hostGlass.status(bypassGlass), background, directSurface,
            windowContent,
        ) { appliedViewportClip }.then(playerSurfaceLayer(progress, directSurface))
        PlayerPage(presentation, options, surface,
            pageExpanded = expanded,
            autoHidePointer = ownsPointer && runCatching { actions?.autoHidePointer() == true }.getOrDefault(false),
            mix = mix,
            readSpectrum = {
                val sample = runtime.clock.sample(presentation.trackKey)
                if (!presentation.externalPlayback && sample.playing == true)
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
            readMode = { if (presentation.externalPlayback) null else runCatching { actions?.mode() }.getOrNull() },
            onMode = { mode -> runtime.localPlayerAction(presentation.trackKey) { actions?.mode(mode) } },
            pageMenu = { size ->
                val menu = moreMenu
                if (menu != null) key(presentation.trackKey) {
                    NativePlayerPopup("更多", "icon_more", size, size * .72f, presentation.trackKey.isNotBlank(),
                        options.reducedMotion, width = 280.dp, hasSubmenus = true) { state ->
                        menu.Content(!presentation.externalPlayback, state::dismiss)
                    }
                } else PlayerMediaButton("更多", "icon_more", size, size * .72f, enabled = false) {}
            },
            queue = { side, iconSize ->
                val queueContent = queue
                if (queueContent != null) NativePlayerPopup("播放列表", "queue", side, iconSize,
                    presentation.trackKey.isNotBlank() && !presentation.externalPlayback, options.reducedMotion,
                    width = 400.dp) { state ->
                    queueContent.invoke(null, state, currentComposer, 0)
                }
                else PlayerMediaButton("播放列表", "queue", side, iconSize, enabled = false) {}
            },
            cornerControls = { size ->
                val localTrack = presentation.trackKey.takeIf { !presentation.externalPlayback }.orEmpty()
                val context = PlayerExtensionClient.Context(localTrack.substringBeforeLast('|', ""),
                    localTrack.substringAfterLast('|', ""))
                PlayerExtensionButtons(extensions, size, context, options.reducedMotion)
            },
            lyrics = { NativeLyricsContent(runtime, Modifier.fillMaxSize(), true) })
    }
}

internal fun playerSurfaceLayer(progress: Float, direct: Boolean): Modifier {
    if (direct && progress == 1f) return Modifier
    return Modifier.graphicsLayer {
        alpha = progress
        compositingStrategy = if (direct) CompositingStrategy.Auto else CompositingStrategy.Offscreen
    }
}
