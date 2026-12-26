@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.host

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.awtClipboard
import com.moriafly.salt.ui.popup.PopupMenuScope
import io.github.gaboron.amllspw.ui.PlayerGlassMenuText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import java.awt.datatransfer.Clipboard
import java.lang.reflect.Method

internal fun PopupMenuScope.immersivePlayerItem(enable: () -> Unit) {
    item(text = { PlayerGlassMenuText("沉浸播放页") }, onClick = enable)
}

/** Supplies the dev24 host's ordinary menu builder with the same live state as its flyout. */
internal class NativeMoreMenu(
    target: NativePlayerTarget.MoreMenu,
    loader: ClassLoader,
    resolve: (NativePlayerTarget.Member) -> Method,
) {
    private val builder = resolve(target.builder)
    private val library = resolve(target.library)
    private val trackFlow = resolve(target.trackFlow)
    private val mediaId = resolve(target.mediaId)
    private val playerState = resolve(target.playerState)
    private val navigation = NativeNavigation(loader)
    private val trackNavigation = NativeTrackNavigation(builder, target.artistNames?.let(resolve), navigation)
    private val monitor = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor", false, loader)
    private val currentMedia = monitor.getMethod("getMediaItem")
    private val controller = Class.forName("com.xuncorp.voxzen.service.PlaybackController", false, loader)
    private val service = controller.getMethod("getService\$Voxzen_composeApp")
    private val lyricsContent = service.returnType.getMethod("getLyricsContent\$Voxzen_composeApp")
    private val media by lazy { currentMedia.invoke(monitor.getField("INSTANCE").get(null)) as StateFlow<*> }
    private val playbackState by lazy { playerState.invoke(null) as StateFlow<*> }
    private val lyrics by lazy {
        val playbackService = service.invoke(controller.getField("INSTANCE").get(null))
        lyricsContent.invoke(playbackService) as StateFlow<*>
    }

    @Composable
    fun Content(allowTrackNavigation: Boolean, enableImmersive: () -> Unit, dismiss: () -> Unit) {
        val navigator = navigation.localNavigator.current
        val clipboard = LocalClipboard.current.awtClipboard
        val item by media.collectAsState()
        val id = item?.let { mediaId.invoke(it) as String }
        val currentTrack = key(id) {
            val track = remember { if (id == null) flowOf(null) else trackFlow.invoke(library.invoke(null), id) as Flow<*> }
            track.collectAsState(null).value
        }
        val state = playbackState.collectAsState()
        val currentLyrics = if (id == null) null else lyrics.collectAsState().value
        val items: PopupMenuScope.() -> Unit = {
            immersivePlayerItem(enableImmersive)
            divider()
            if (allowTrackNavigation && currentTrack != null) trackNavigation.append(this, currentTrack, navigator)
            builder.invoke(null, currentTrack, item, navigator, clipboard, currentLyrics, id, state, this)
        }
        NativeGlassMenu(items, dismiss)
    }
}
