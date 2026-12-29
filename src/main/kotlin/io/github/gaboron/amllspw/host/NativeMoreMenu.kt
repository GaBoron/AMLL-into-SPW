@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.host

import io.github.gaboron.spwhooks.navigation.MenuBindings
import io.github.gaboron.spwhooks.navigation.NativeNavigation
import io.github.gaboron.spwhooks.compose.NativePlayerTarget

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.awtClipboard
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.popup.PopupMenuScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import java.lang.reflect.Method

internal fun PopupMenuScope.immersivePlayerItem(enable: () -> Unit) {
    item(text = { Text("沉浸播放页") }, onClick = enable)
}

/** Supplies the host's ordinary menu builder with the same live state as its flyout. */
internal class NativeMoreMenu(
    target: NativePlayerTarget.MoreMenu,
    loader: ClassLoader,
    resolve: (NativePlayerTarget.Member) -> Method,
) : MenuBindings(loader, resolve(target.playerState)) {
    private val builder = resolve(target.builder)
    private val library = resolve(target.library)
    private val trackFlow = resolve(target.trackFlow)
    private val mediaId = resolve(target.mediaId)
    private val lyricsActionFactory = target.lyricsActionFactory?.let(resolve)
    private val lyricsActionEnabled = target.lyricsActionEnabled?.let(resolve)
    private val navigation = NativeNavigation(loader)
    private val trackNavigation = NativeTrackNavigation(builder, target.artistNames?.let(resolve), navigation)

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
        val lyricsAction = lyricsActionFactory?.invoke(null, currentLyrics, currentComposer, 0)
        val lyricsEnabled = lyricsActionEnabled?.let { enabled ->
            remember(currentLyrics) { enabled.invoke(null, currentLyrics) as Boolean }
        } ?: false
        val items: PopupMenuScope.() -> Unit = {
            immersivePlayerItem(enableImmersive)
            divider()
            if (allowTrackNavigation && currentTrack != null) trackNavigation.append(this, currentTrack, navigator)
            if (lyricsActionFactory != null && lyricsActionEnabled != null) {
                builder.invoke(null, currentTrack, item, navigator, currentLyrics, lyricsEnabled, state, lyricsAction, this)
            } else {
                builder.invoke(null, currentTrack, item, navigator, clipboard, currentLyrics, id, state, this)
            }
        }
        NativeGlassMenu(items, dismiss)
    }
}
