@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import com.moriafly.salt.ui.popup.PopupState
import io.github.gaboron.amllspw.ui.LocalPlayerGlassPopups
import io.github.gaboron.amllspw.ui.PlayerGlassPopupEntry
import io.github.gaboron.amllspw.ui.PlayerIcon
import io.github.gaboron.amllspw.ui.PlayerMediaButton

/** Anchors rebuilt-player popups to their own button and the existing glass backdrop. */
@Composable
internal fun NativePlayerPopup(
    label: String, icon: String, side: Float, iconSize: Float, enabled: Boolean, reducedMotion: Boolean,
    width: Dp, hasSubmenus: Boolean = false, content: @Composable (PopupState) -> Unit,
) {
    val state = remember { PopupState(false) }
    LaunchedEffect(enabled) { if (!enabled) state.dismiss() }
    val sourceIconSize by rememberUpdatedState(iconSize)
    val entry = remember(state) { PlayerGlassPopupEntry(label, state::dismiss) }.also {
        it.width = width
        it.hasSubmenus = hasSubmenus
        it.source = { PlayerIcon(icon, null, Modifier.size(sourceIconSize.dp)) }
    }
    val drawContent by rememberUpdatedState(content)
    val draw: @Composable () -> Unit = remember(state) { { drawContent(state) } }
    val host = LocalPlayerGlassPopups.current
    DisposableEffect(entry, host) { onDispose { entry.expanded = false } }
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
