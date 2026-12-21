@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class)
package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.awtClipboard
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import com.xuncorp.spw.workshop.api.WorkshopApi
import io.github.gaboron.amllspw.ui.*
import kotlin.math.roundToInt

/** Owns the menu outside the scene crossfade so a departing track cannot retain an active menu. */
@Composable
internal fun LyricsContextMenu(runtime: AmllRuntime, presentation: LyricsPresentation,
    options: RenderOptions, modifier: Modifier, content: @Composable () -> Unit) {
    val clipboard = LocalClipboard.current
    var sharing by remember(presentation.trackKey, presentation.document) { mutableStateOf(false) }
    // Only the rebuilt page provides this host; the original page keeps its native menu renderer.
    val glassHost = LocalPlayerGlassPopups.current
    var anchor by remember(presentation.trackKey, presentation.document, glassHost) { mutableStateOf<IntOffset?>(null) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val dismiss by rememberUpdatedState { anchor = null }
    val open by rememberUpdatedState<(IntOffset) -> Unit>({
        if (runtime.isActive && !sharing) anchor = it
    })
    Box(modifier.fillMaxSize().onGloballyPositioned { coordinates = it }
        .lyricContextMenuGesture(presentation.trackKey to presentation.document) {
            open(IntOffset(it.x.roundToInt(), it.y.roundToInt()))
        }) {
        val visible = LocalHdrVisible.current && anchor == null && !sharing && glassHost?.active != true
        CompositionLocalProvider(LocalHdrVisible provides visible) { content() }
        if (sharing && runtime.isActive) {
            LyricSharePopup(presentation, options.translationLanguage, dismiss = { sharing = false },
                copyText = { LyricClipboard.copy(it, clipboard) },
                copyImage = { LyricClipboard.copyImage(it, clipboard.awtClipboard) })
        }
        val point = anchor
        if (point != null && runtime.isActive) {
            val navigation = remember {
                runCatching { NativeNavigation(WorkshopApi::class.java.classLoader) }
            }
            val navigator = navigation.getOrNull()?.localNavigator?.current
            val canShare = !presentation.loading && !presentation.isInstrumental &&
                presentation.document.lines.any { it.text.isNotBlank() }
            fun save(action: () -> Unit) {
                try { action() }
                catch (failure: Exception) {
                    reportMenuFailure("歌词设置保存失败", failure)
                }
            }
            val entries = listOf(
                LyricMenuItem("歌词分享", canShare) { dismiss(); sharing = true },
                LyricMenuItem("显示翻译", checked = options.translation, separatorBefore = true) {
                    save { runtime.preferences.setTranslation(!options.translation) }
                },
                LyricMenuItem("显示歌词自带罗马音", checked = options.romanization) {
                    save { runtime.preferences.setRomanization(!options.romanization) }
                },
                LyricMenuItem("自动补充日语罗马音", checked = options.automaticJapaneseRuby) {
                    save { runtime.preferences.setJapaneseRuby(!options.automaticJapaneseRuby) }
                },
                LyricMenuItem("自动补充日语振假名", checked = options.automaticFurigana) {
                    save { runtime.preferences.setFurigana(!options.automaticFurigana) }
                },
                LyricMenuItem("显示底栏信息", checked = !options.hideFooter) {
                    save { runtime.preferences.setFooterVisible(options.hideFooter) }
                },
                LyricMenuItem("插件设置", separatorBefore = true) {
                    runCatching {
                        val host = navigation.getOrThrow()
                        val route = host.route("ModConfigContent", String::class.java).newInstance(runtime.pluginId)
                        host.open(checkNotNull(navigator), route)
                    }.onFailure { failure ->
                        val cause = failure.cause ?: failure
                        reportMenuFailure("无法打开插件设置", cause)
                    }
                },
            )
            if (glassHost != null) {
                val localPoint = Offset(point.x.toFloat(), point.y.toFloat())
                val windowPoint = coordinates?.takeIf { it.isAttached }?.localToWindow(localPoint) ?: localPoint
                GlassLyricsMenu(glassHost, IntOffset(windowPoint.x.roundToInt(), windowPoint.y.roundToInt()),
                    dismiss, entries)
            } else {
                val position = remember(point) { lyricMenuPosition(point) }
                NativeLyricsMenu(position, dismiss, entries)
            }
        }
    }
}

@Composable
private fun GlassLyricsMenu(host: PlayerGlassPopups, point: IntOffset, dismiss: () -> Unit, entries: List<LyricMenuItem>) {
    val onDismiss by rememberUpdatedState(dismiss)
    val entry = remember { PlayerGlassPopupEntry("歌词菜单") { onDismiss() }.also {
        it.atPointer = true
        it.width = 300.dp
    } }
    DisposableEffect(entry) { onDispose { entry.expanded = false } }
    val draw: @Composable () -> Unit = {
        PlayerGlassMenu(active = entry.expanded) {
            entries.forEach { item ->
                if (item.separatorBefore) PlayerGlassMenuDivider()
                PlayerGlassMenuItem(entry.expanded && item.enabled, { dismiss(); item.onClick() }) {
                    PlayerGlassMenuText(item.text, item.enabled, item.checked)
                }
            }
        }
    }
    SideEffect {
        entry.anchor = IntRect(point, IntSize(1, 1))
        entry.content = draw
        entry.expanded = true
        host.show(entry)
    }
}

/** Keep native popup positioning relative to the lyrics surface and flip at the window edges. */
internal fun lyricMenuPosition(point: IntOffset): PopupPositionProvider = object : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
        layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = anchorBounds.left + point.x
        val y = anchorBounds.top + point.y
        return IntOffset(
            (if (x + popupContentSize.width <= windowSize.width) x else x - popupContentSize.width)
                .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            (if (y + popupContentSize.height <= windowSize.height) y else y - popupContentSize.height)
                .coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}

private fun reportMenuFailure(message: String, cause: Throwable) {
    AmllLog.error(message, cause)
    runCatching {
        WorkshopApi.ui.toast("$message：${cause.message ?: cause.javaClass.simpleName}。${DiagnosticActions.HINT}",
            WorkshopApi.Ui.ToastType.Error)
    }
}
