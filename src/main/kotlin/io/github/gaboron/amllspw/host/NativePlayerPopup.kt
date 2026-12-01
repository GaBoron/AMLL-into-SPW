@file:OptIn(androidx.compose.runtime.InternalComposeApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import com.moriafly.salt.ui.popup.PopupState
import io.github.gaboron.amllspw.ui.LocalPlayerGlassPopups
import io.github.gaboron.amllspw.ui.PlayerGlassPopupEntry
import io.github.gaboron.amllspw.ui.PlayerIcon
import io.github.gaboron.amllspw.ui.PlayerMediaButton
import java.lang.reflect.Method

/** Uses the host flyout and the state shared by its controls and queue content. */
internal class NativePlayerPopup(private val content: Method, private val glassQueue: Boolean) {
    private var navigationState by mutableStateOf<PopupState?>(null)

    fun isTrackMenuOpen(): Boolean = navigationState?.expend == true

    @Composable
    fun Button(label: String, icon: String, side: Float, iconSize: Float, enabled: Boolean, reducedMotion: Boolean,
        allowTrackNavigation: Boolean = false) {
        val state = remember { PopupState(false) }
        LaunchedEffect(enabled) { if (!enabled) state.dismiss() }
        if (glassQueue) QueueButton(state, label, icon, side, iconSize, enabled, reducedMotion)
        else Box {
            if (allowTrackNavigation) DisposableEffect(state) {
                navigationState = state
                onDispose { if (navigationState === state) navigationState = null }
            }
            PlayerMediaButton(label, icon, side, iconSize, enabled, reducedMotion, state::expend)
            content.invoke(null, state, currentComposer, 0)
        }
    }

    @Composable
    private fun QueueButton(state: PopupState, label: String, icon: String, side: Float, iconSize: Float,
        enabled: Boolean, reducedMotion: Boolean) {
        val sourceIconSize by rememberUpdatedState(iconSize)
        val entry = remember(state) { PlayerGlassPopupEntry(label, state::dismiss) }.also {
            it.width = 400.dp
            it.source = { PlayerIcon(icon, null, Modifier.size(sourceIconSize.dp)) }
        }
        val draw: @Composable () -> Unit = remember(state) { { content.invoke(null, state, currentComposer, 0) } }
        val host = LocalPlayerGlassPopups.current
        Box(Modifier.onGloballyPositioned { entry.anchor = it.boundsInWindow().roundToIntRect() }
            .graphicsLayer { alpha = if (entry.sourceHidden) 0f else 1f }) {
            PlayerMediaButton(label, icon, side, iconSize, enabled && host != null, reducedMotion, state::expend)
            val expanded = state.expend && enabled
            SideEffect {
                entry.expanded = expanded
                if (expanded && host != null) {
                    entry.content = draw
                    host.show(entry)
                }
            }
        }
    }
}
