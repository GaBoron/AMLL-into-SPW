package io.github.gaboron.amllspw.host

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.PopupPositionProvider
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.popup.PopupActionMenu

internal data class LyricMenuItem(
    val text: String,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val separatorBefore: Boolean = false,
    val onClick: () -> Unit,
)

/** Uses the host's Salt UI theme, placement and keyboard handling. */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun NativeLyricsMenu(position: PopupPositionProvider, dismiss: () -> Unit, entries: List<LyricMenuItem>) {
    PopupActionMenu(expanded = true, onDismissRequest = dismiss, popupPositionProvider = position) {
        for (entry in entries) {
            if (entry.separatorBefore) divider()
            val text: @Composable () -> Unit = { Text(entry.text) }
            val checked = entry.checked
            if (checked == null) item(text, entry.onClick, enabled = entry.enabled)
            else toggleItem(text, checked, { entry.onClick() }, enabled = entry.enabled)
        }
    }
}
