@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.host

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.popup.PopupMenuScope
import io.github.gaboron.amllspw.ui.OriginalBackgroundOptions
import io.github.gaboron.amllspw.ui.OriginalControlOptions
import io.github.gaboron.amllspw.ui.OriginalLyricOptions
import io.github.gaboron.amllspw.ui.OriginalSettings
import io.github.gaboron.amllspw.ui.PlayerGlassMenuText
import io.github.gaboron.amllspw.ui.PlayerLyricVisibility

private fun PopupMenuScope.toggle(label: String, value: Boolean, update: (Boolean) -> Unit) {
    toggleItem(text = { PlayerGlassMenuText(label) }, checked = value, onCheckedChange = update, closeOnClick = false)
}

/** Use the player's More button, menu rows and submenu stack, including drag selection and return gestures. */
@Composable
internal fun OriginalMenu(size: Float, settings: OriginalSettings, visibility: PlayerLyricVisibility,
    enableImmersive: () -> Unit = {}, change: (OriginalSettings?) -> Unit) {
    NativePlayerPopup("原生 AMLL 菜单", "icon_more", size, size * .72f, enabled = true,
        reducedMotion = false, width = 300.dp, hasSubmenus = true) { popup ->
        NativeGlassMenu(dismiss = popup::dismiss, builder = {
            item(text = { PlayerGlassMenuText("退出原生 AMLL") }, onClick = { change(null) })
            item(text = { PlayerGlassMenuText("恢复上游默认设置") }, closeOnClick = false,
                onClick = {
                    visibility.reset()
                    change(OriginalSettings())
                })
            divider()
            item(text = { PlayerGlassMenuText("沉浸播放页") }, onClick = enableImmersive)
            with(settings) {
                toggle("显示歌词", !visibility.hidden.value) { visibility.hidden.value = !it }
                toggle("显示翻译", translation) { change(copy(translation = it)) }
                toggle("显示行级音译", romanization) { change(copy(romanization = it)) }
                toggle("音译排在翻译前", romanizationFirst) { change(copy(romanizationFirst = it)) }
            }
            divider()
            glassSubmenu("歌词样式") { OriginalLyricOptions(settings, it, change) }
            glassSubmenu("背景效果") { OriginalBackgroundOptions(settings, it, change) }
            glassSubmenu("封面与控件") { OriginalControlOptions(settings, it, change) }
        })
    }
}
