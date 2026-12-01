@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.gaboron.amllspw.host.NativeGlassMenu
import io.github.gaboron.amllspw.host.NativePlayerPopup
import io.github.gaboron.amllspw.ui.LocalPlayerGlassPopups
import io.github.gaboron.amllspw.ui.PlayerGlassPopupHost
import io.github.gaboron.amllspw.ui.PlayerGlassPopups
import io.github.gaboron.amllspw.ui.playerGlassBackdrop
import org.jetbrains.skia.Bitmap

internal fun verifyPlayerMoreMenu() {
    val popups = PlayerGlassPopups()
    var toggled: Boolean? = null
    val scene = ImageComposeScene(width = 420, height = 320) {
        val backdrop = rememberLayerBackdrop()
        CompositionLocalProvider(LocalPlayerGlassPopups provides popups) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().playerGlassBackdrop(backdrop).background(Color(0xff202020)))
                Box(Modifier.offset(342.dp, 244.dp)) {
                    NativePlayerPopup("更多", "icon_more", 48f, 30f, enabled = true, reducedMotion = true,
                        width = 280.dp, hasSubmenus = true) { state ->
                        NativeGlassMenu(dismiss = state::dismiss, builder = {
                            toggleItem(
                                text = { Box(Modifier.size(24.dp).background(Color.Red)) },
                                checked = false,
                                onCheckedChange = { toggled = it },
                                closeOnClick = false,
                            )
                            submenu(text = { Box(Modifier.size(20.dp).background(Color.Green)) }) {
                                item(text = { Box(Modifier.size(16.dp).background(Color.Blue)) }, onClick = {})
                            }
                        })
                    }
                }
                PlayerGlassPopupHost(popups, backdrop, reducedMotion = true)
            }
        }
    }
    try {
        var frame = 0L
        fun draw() = scene.render(frame.also { frame += 16_666_667L })
        fun click(point: Offset) {
            scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, point, type = PointerType.Touch)
        }
        fun find(color: Int): Offset? = draw().use { image ->
            Bitmap.makeFromImage(image).use scan@{ pixels ->
                for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                    if (pixels.getColor(x, y) == color) return@scan Offset(x + .5f, y + .5f)
                }
                null
            }
        }
        draw().close()
        check(popups.current == null)
        click(Offset(366f, 268f))
        repeat(4) { draw().close() }
        check(popups.current?.let { it.label == "更多" && it.expanded && it.hasSubmenus } == true) {
            "The first more-button click must open the rebuilt player's glass popup"
        }
        val toggle = checkNotNull(find(0xffff0000.toInt())) { "The host toggle label must render in the glass popup" }
        click(toggle)
        draw().close()
        check(toggled == true && popups.current?.expanded == true) { "The host toggle must activate without closing" }
        click(checkNotNull(find(0xff00ff00.toInt())))
        repeat(4) { draw().close() }
        check(find(0xff0000ff.toInt()) != null) { "The host submenu must render in the glass popup" }
    } finally {
        scene.close()
    }
    println("Player more menu: first open, native toggle and glass submenu passed")
}
