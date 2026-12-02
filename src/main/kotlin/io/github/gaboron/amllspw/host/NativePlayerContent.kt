@file:OptIn(androidx.compose.runtime.InternalComposeApi::class)
package io.github.gaboron.amllspw.host

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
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
import io.github.gaboron.amllspw.ui.playerGenieShader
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
    private var windowPlayerSheet: Any? by mutableStateOf(null)
    private data class MiniCoverAnchor(val windowSize: IntSize, val bounds: Rect)
    private var miniCoverAnchor: MiniCoverAnchor? by mutableStateOf(null)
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
                playerGenieShader.preload()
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
        target.pointerSetting?.takeIf { actions != null }?.let { pointer ->
            runCatching {
                handles += WorkshopApi.hookRegistrar.hookMethod(pointer.getter.owner.replace('/', '.'),
                    pointer.getter.name, emptyList()) {
                    before { call ->
                        // The setting UI and the rebuilt page still see the real preference.
                        if (rebuilding(runtime) && windowPlayerSheet != null &&
                            isHostCallSite(pointer.getter) { it in pointer.callers })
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
        val mount = target.windowPlayerMount
        val scaffold = mount.scaffold
        handles += WorkshopApi.hookRegistrar.afterComposable(scaffold.owner.replace('/', '.'), scaffold.name,
            mount.caller.owner.replace('/', '.'), scaffold.parameters) {
            WindowContent(runtime)
        }
        ready = true
        pageBridge = runCatching { RebuiltPlayerBridge(active = { rebuilding(runtime) && windowPlayerSheet != null }) }.onFailure {
            System.err.println("AMLL: 播放页联动接口不可用：" + it.message)
        }.getOrNull()
    }

    override fun close() {
        ready = false
        ownsPointer = false
        preferenceCollection?.cancel()
        preferenceCollection = null
        windowPlayerSheet = null
        miniCoverAnchor = null
        val old = handles.asReversed().toTypedArray()
        handles.clear()
        val bridge = pageBridge
        pageBridge = null
        closePluginResources(bridge, *old, spectrum)
    }

    private fun rebuilding(runtime: AmllRuntime): Boolean = ready && rebuildPage && runtime.isActive

    private fun hideGlass(runtime: AmllRuntime): Boolean = rebuilding(runtime) &&
        windowPlayerSheet?.let { sheetExpanded.invoke(it) == true || reveal(it) > 0f } == true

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

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun Chrome(runtime: AmllRuntime, original: Method, arguments: List<Any?>) {
        val flags = List(original.parameterCount - arguments.size - 1) { 0 }
        var actual = arguments
        if (rebuilding(runtime)) {
            val state = currentComposer.consume(sheetLocal)
            if (windowPlayerSheet === state && (sheetExpanded.invoke(state) == true || reveal(state) == 1f)) return
            if (windowPlayerSheet === state && original != theme) {
                val windowInfo = LocalWindowInfo.current
                actual = arguments.toMutableList().apply {
                    // FloatPlaybackCover supplies its layout modifier as the fifth argument.
                    this[4] = (this[4] as Modifier).onGloballyPositioned { coordinates ->
                        if (windowPlayerSheet === state && sheetExpanded.invoke(state) != true && reveal(state) == 0f) {
                            val size = coordinates.size
                            val position = coordinates.positionInWindow()
                            if (size.width > 0 && size.height > 0 && position.x.isFinite() && position.y.isFinite()) {
                                miniCoverAnchor = MiniCoverAnchor(windowInfo.containerSize,
                                    Rect(position, Size(size.width.toFloat(), size.height.toFloat())))
                            }
                        }
                    }
                }
            }
        }
        // Keep the host's BoxScope alignment when restoring its mini player.
        original.invoke(null, *(actual + currentComposer + flags).toTypedArray())
    }

    @Composable
    fun Content(runtime: AmllRuntime, arguments: List<Any?>) {
        if (rebuilding(runtime)) {
            if (windowPlayerSheet === currentComposer.consume(sheetLocal)) {
                // Keep the scaffold measured without drawing a second playback page.
                Spacer(Modifier.fillMaxSize())
                return
            }
        }
        original.invoke(null, *(arguments + currentComposer + listOf(0, 0)).toTypedArray())
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun WindowContent(runtime: AmllRuntime) {
        if (!rebuilding(runtime)) return
        val options by runtime.preferences.options.collectAsState()
        val state = currentComposer.consume(sheetLocal)
        val expanded = sheetExpanded.invoke(state) == true
        val windowSize = LocalWindowInfo.current.containerSize
        // Draw beside the scaffold in its full-window Box, below the host's title bar.
        key(state) {
            WindowPlayerPage(expanded, options.reducedMotion, windowSize, windowPlayerSheet === state,
                onMount = {
                    miniCoverAnchor = null
                    windowPlayerSheet = state
                },
                onUnmount = {
                    if (windowPlayerSheet === state) {
                        windowPlayerSheet = null
                        miniCoverAnchor = null
                    }
                },
                dockInWindow = miniCoverAnchor?.takeIf { it.windowSize == windowSize }?.bounds) { interactive ->
                PlayerTheme {
                    RebuiltPage(runtime, interactive)
                }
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
    private fun RebuiltPage(runtime: AmllRuntime, expanded: Boolean) {
        val options by runtime.preferences.options.collectAsState()
        val presentation by runtime.presentation.collectAsState()
        val mix by runtime.mix.collectAsState()
        PlayerPage(presentation, options, Modifier,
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
