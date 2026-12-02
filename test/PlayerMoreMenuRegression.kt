@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.gaboron.amllspw.host.NativeGlassMenu
import io.github.gaboron.amllspw.host.NativePlayerPopup
import io.github.gaboron.amllspw.ui.LocalPlayerGlassPopups
import io.github.gaboron.amllspw.ui.LocalPlayerColor
import io.github.gaboron.amllspw.ui.PlayerGlassPopupHost
import io.github.gaboron.amllspw.ui.PlayerGlassPopups
import io.github.gaboron.amllspw.ui.playerGlassBackdrop
import io.github.gaboron.amllspw.ui.playerGlassSurface
import org.jetbrains.skia.Bitmap

internal fun verifyPlayerMoreMenu() {
    val popups = PlayerGlassPopups()
    val expanded = mutableStateOf(true)
    val ink = Color(0xffa0cfd0)
    var toggled: Boolean? = null
    val scene = ImageComposeScene(width = 420, height = 320) {
        val backdrop = rememberLayerBackdrop()
        SideEffect { popups.setPageExpanded(expanded.value) }
        CompositionLocalProvider(LocalPlayerGlassPopups provides popups, LocalPlayerColor provides ink) {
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
                            submenu(text = { Box(Modifier.size(20.dp).background(Color.Green)) },
                                leadingIcon = { Box(Modifier.size(16.dp).background(Color.Yellow)) }) {
                                item(text = { Box(Modifier.size(16.dp).background(Color.Blue)) }, onClick = {})
                            }
                        })
                    }
                }
                if (expanded.value) PlayerGlassPopupHost(popups, backdrop, reducedMotion = true)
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
        val entry = checkNotNull(popups.current)
        check(entry.sourceColor == ink) { "The popup lost the source button's artwork tint" }
        val toggle = checkNotNull(find(0xffff0000.toInt())) { "The host toggle label must render in the glass popup" }
        click(toggle)
        draw().close()
        check(toggled == true && popups.current?.expanded == true) { "The host toggle must activate without closing" }
        val submenu = checkNotNull(find(0xff00ff00.toInt()))
        check(submenu.x == toggle.x) { "A leading icon changed the text alignment" }
        click(submenu)
        repeat(4) { draw().close() }
        check(find(0xff0000ff.toInt()) != null) { "The host submenu must render in the glass popup" }
        expanded.value = false
        draw().close()
        check(popups.current == null && !entry.sourceHidden && find(0xff0000ff.toInt()) == null) {
            "The collapsing page retained a glass popup or its source mask"
        }
    } finally {
        scene.close()
    }
    verifyClosingGlassOutline()
    println("Player more menu: source tint, aligned rows, submenu, page collapse and closing outline passed")
}

private fun verifyClosingGlassOutline() {
    val base = 0xffb27a63.toInt()
    val outline = GenericShape { size, _ -> addOval(Rect(Offset.Zero, size)) }
    val scene = ImageComposeScene(width = 180, height = 160) {
        val backdrop = rememberLayerBackdrop()
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().playerGlassBackdrop(backdrop).background(Color(base)))
            Box(Modifier.offset(46.dp, 40.dp).size(88.dp, 80.dp)
                .playerGlassSurface(backdrop, dark = true, shape = { outline }, optics = { .08f },
                    frost = { 4f }, opacity = { .8f }, merged = { false }, clipResult = { true },
                    layer = { alpha = .8f }))
        }
    }
    try {
        scene.render().use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                check(pixels.getColor(90, 80) != base) { "The returning glass button did not render" }
                val corners = listOf(47 to 41, 132 to 41, 47 to 118, 132 to 118)
                check(corners.all { (x, y) -> pixels.getColor(x, y) == base }) {
                    "The closing glass result leaked into the rectangular layer around the button"
                }
            }
        }
    } finally { scene.close() }
}
