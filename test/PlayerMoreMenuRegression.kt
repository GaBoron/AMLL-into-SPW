@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.ScrollState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntRect
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.gaboron.amllspw.host.NativeGlassMenu
import io.github.gaboron.amllspw.host.NativePlayerPopup
import io.github.gaboron.amllspw.ui.LocalPlayerGlassDark
import io.github.gaboron.amllspw.ui.LocalPlayerGlassPopups
import io.github.gaboron.amllspw.ui.LocalPlayerColor
import io.github.gaboron.amllspw.ui.PlayerGlassMenu
import io.github.gaboron.amllspw.ui.PlayerGlassMenuItem
import io.github.gaboron.amllspw.ui.PlayerGlassPopupEntry
import io.github.gaboron.amllspw.ui.PlayerGlassPopupHost
import io.github.gaboron.amllspw.ui.PlayerGlassPopups
import io.github.gaboron.amllspw.ui.playerGlassBackdrop
import io.github.gaboron.amllspw.ui.playerGlassSurface
import io.github.gaboron.amllspw.ui.preloadPlayerIcons
import org.jetbrains.skia.Bitmap
import kotlin.math.abs

internal fun verifyPlayerMoreMenu() {
    val popups = PlayerGlassPopups()
    val expanded = mutableStateOf(true)
    val ink = Color(0xffa0cfd0)
    var toggled: Boolean? = null
    var childActions = 0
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
                                submenu(text = { Box(Modifier.size(16.dp).background(Color.Blue)) }) {
                                    item(text = { Box(Modifier.size(16.dp).background(Color.Magenta)) },
                                        onClick = { childActions++ })
                                }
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
        fun pointer(type: PointerEventType, point: Offset) = scene.sendPointerEvent(type, point, type = PointerType.Touch)
        fun click(point: Offset) {
            pointer(PointerEventType.Press, point)
            pointer(PointerEventType.Release, point)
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
        val opener = Offset(366f, 268f)
        pointer(PointerEventType.Press, opener)
        pointer(PointerEventType.Move, opener + Offset(32f, 0f))
        repeat(4) { draw().close() }
        check(popups.current == null) { "Dragging the closed more button must not open its menu" }
        pointer(PointerEventType.Release, opener + Offset(32f, 0f))
        click(opener)
        repeat(4) { draw().close() }
        check(popups.current?.let { it.label == "更多" && it.expanded && it.hasSubmenus } == true) {
            "A click must open the glass menu after a cancelled button drag"
        }
        val entry = checkNotNull(popups.current)
        check(entry.sourceColor == ink) { "The popup lost the source button's artwork tint" }
        val toggle = checkNotNull(find(0xffff0000.toInt())) { "The host toggle label must render in the glass popup" }
        click(toggle)
        draw().close()
        check(toggled == true && popups.current?.expanded == true) { "The host toggle must activate without closing" }
        val submenu = checkNotNull(find(0xff00ff00.toInt()))
        check(submenu.x == toggle.x) { "A leading icon changed the text alignment" }
        toggled = null
        pointer(PointerEventType.Press, toggle)
        pointer(PointerEventType.Move, Offset(20f, 180f))
        pointer(PointerEventType.Release, Offset(20f, 180f))
        check(toggled == null && entry.expanded) { "Releasing outside the glass menu must cancel selection" }
        pointer(PointerEventType.Press, toggle)
        pointer(PointerEventType.Move, submenu)
        pointer(PointerEventType.Release, submenu)
        repeat(4) { draw().close() }
        check(find(0xff0000ff.toInt()) != null && toggled == null && childActions == 0) {
            "Drag release must activate the destination row exactly once"
        }
        fun marker(color: Int) = checkNotNull(find(color)) { "Missing menu marker $color" }
        fun tap(point: Offset) {
            click(point)
            repeat(5) { draw().close() }
        }
        val green = 0xff00ff00.toInt()
        val blue = 0xff0000ff.toInt()
        val magenta = 0xffff00ff.toInt()
        tap(marker(green) + Offset(96f, -16f)) // Inside the top padding, above the header row.
        tap(marker(blue))
        tap(marker(magenta) + Offset(96f, -109f)) // Exposed second level.
        check(find(magenta) == null && find(blue) != null && childActions == 0) {
            "Expected second level after tap, got ${find(magenta)}, ${find(blue)}, ${find(green)}"
        }
        tap(marker(blue))
        tap(marker(magenta) + Offset(96f, -162f)) // Exposed root.
        check(find(blue) == null && find(0xffff0000.toInt()) != null &&
            entry.expanded && toggled == null) { "Tapping the exposed root must return without toggling its row" }
        entry.dismiss()
        repeat(4) { draw().close() }
        click(opener)
        repeat(4) { draw().close() }
        val reopenedSubmenu = checkNotNull(find(0xff00ff00.toInt()))
        pointer(PointerEventType.Press, reopenedSubmenu)
        val deadline = System.nanoTime() + 2_000_000_000L
        var child = find(0xff0000ff.toInt())
        while (child == null && System.nanoTime() < deadline) {
            Thread.sleep(20)
            child = find(0xff0000ff.toInt())
        }
        check(child != null) { "Dwelling on the submenu should open it before release" }
        pointer(PointerEventType.Release, reopenedSubmenu)
        repeat(4) { draw().close() }
        check(find(0xff0000ff.toInt()) != null && childActions == 0) {
            "Releasing after dwell must leave the submenu open"
        }
        expanded.value = false
        draw().close()
        check(popups.current == null && !entry.sourceHidden && find(0xff0000ff.toInt()) == null) {
            "The collapsing page retained a glass popup or its source mask"
        }
    } finally {
        scene.close()
    }
    verifyGlassBackdrop()
    verifyClosingGlassOutline()
    verifyPlaylistOpeningGlyph()
    verifyElasticGlassPress()
    println("Player glass popups: opening motion, button and queue glyph drags, dwell, elasticity and scroll arbitration passed")
}

private fun verifyElasticGlassPress() {
    val popups = PlayerGlassPopups()
    val scroll = ScrollState(0)
    val rowCount = mutableStateOf(2)
    var marker: LayoutCoordinates? = null
    var actions = 0
    val entry = PlayerGlassPopupEntry("Context menu") {}.apply {
        atPointer = true
        anchor = IntRect(210, 60, 211, 61)
        width = 200.dp
        expanded = true
        content = {
            PlayerGlassMenu(scroll = scroll) {
                repeat(rowCount.value) { index ->
                    PlayerGlassMenuItem(onClick = { actions++ }) {
                        if (index == 0) Box(Modifier.size(16.dp).onGloballyPositioned { marker = it }.background(Color.Red))
                    }
                }
            }
        }
    }
    popups.show(entry)
    val scene = ImageComposeScene(width = 500, height = 320) {
        val backdrop = rememberLayerBackdrop()
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().playerGlassBackdrop(backdrop).background(Color.DarkGray))
            PlayerGlassPopupHost(popups, backdrop, reducedMotion = false)
        }
    }
    try {
        var frame = 0L
        fun advance(count: Int) = repeat(count) { scene.render(frame).close(); frame += 16_666_667L }
        fun markerBounds() = checkNotNull(marker).boundsInWindow(clipBounds = false)
        fun mouse(type: PointerEventType, point: Offset) {
            scene.sendPointerEvent(type, point, type = PointerType.Mouse, timeMillis = frame / 1_000_000L,
                buttons = PointerButtons(isPrimaryPressed = type != PointerEventType.Release),
                button = if (type == PointerEventType.Move) null else PointerButton.Primary)
        }
        advance(7)
        val first = markerBounds()
        advance(26)
        val idle = markerBounds()
        check(first.width > 5f && first.width < idle.width - 1f) {
            "The menu should already be opening at frame seven and reach its full size later"
        }
        mouse(PointerEventType.Press, idle.center)
        advance(28)
        val lifted = markerBounds()
        check(lifted.width > idle.width + .6f) { "Pressing a row should swell the whole card" }
        val outside = Offset(135f, idle.center.y)
        val moving = List(12) { index ->
            // Multiple pointer moves per frame must not restart the animation clock.
            val x = 207f - index * 6f
            mouse(PointerEventType.Move, Offset(x, outside.y))
            mouse(PointerEventType.Move, Offset(x - 3f, outside.y))
            advance(1)
            markerBounds()
        }
        check(moving.drop(2).zipWithNext().all { (previous, next) ->
            previous.center.x - next.center.x > .1f && next.width > previous.width
        }) { "An ongoing edge drag should keep moving and stretching on each frame: $moving" }
        mouse(PointerEventType.Move, outside)
        advance(12)
        val pulled = markerBounds()
        check(pulled.center.x < lifted.center.x - 8f && pulled.width > lifted.width + .3f) {
            "Dragging beyond the edge should pull and stretch the card"
        }
        mouse(PointerEventType.Release, outside)
        advance(40)
        val settled = markerBounds()
        check(abs(settled.center.x - idle.center.x) < 1f && abs(settled.width - idle.width) < 1f && actions == 0) {
            "An outside release should return the card to rest without selecting"
        }

        rowCount.value = 18
        advance(4)
        check(scroll.maxValue > 0)
        val from = markerBounds().center + Offset(0f, 100f)
        val to = from - Offset(0f, 75f)
        scene.sendPointerEvent(PointerEventType.Press, from, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Move, to, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Release, to, type = PointerType.Touch)
        advance(8)
        check(scroll.value > 0 && actions == 0) { "Overflowing menus should scroll without selecting the release row" }
    } finally {
        scene.close()
    }
}

private fun verifyPlaylistOpeningGlyph() {
    preloadPlayerIcons {}
    val popups = PlayerGlassPopups()
    val ink = Color(0xff20fc70)
    val scene = ImageComposeScene(width = 560, height = 360) {
        val backdrop = rememberLayerBackdrop()
        CompositionLocalProvider(LocalPlayerGlassPopups provides popups, LocalPlayerColor provides ink) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().playerGlassBackdrop(backdrop).background(Color(0xff202020)))
                Box(Modifier.offset(490.dp, 292.dp)) {
                    NativePlayerPopup("播放列表", "queue", 46f, 28f, enabled = true, reducedMotion = false,
                        width = 480.dp, pinOpeningGlyph = true) { Box(Modifier.size(456.dp, 210.dp)) }
                }
                PlayerGlassPopupHost(popups, backdrop, reducedMotion = false)
            }
        }
    }
    try {
        var frame = 0L
        fun draw() = scene.render(frame.also { frame += 16_666_667L })
        fun glyph(exact: Boolean = false): IntRect? = draw().use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                var left = pixels.width
                var right = -1
                var top = pixels.height
                var bottom = -1
                for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                    val color = pixels.getColor(x, y)
                    val green = color ushr 8 and 255
                    val matches = if (exact) color == 0xff20fc70.toInt()
                        else green >= 95 && green >= (color ushr 16 and 255) + 60 && green >= (color and 255) + 35
                    if (!matches) continue
                    left = minOf(left, x)
                    right = maxOf(right, x)
                    top = minOf(top, y)
                    bottom = maxOf(bottom, y)
                }
                if (right < 0) null else IntRect(left, top, right + 1, bottom + 1)
            }
        }
        repeat(3) { draw().close() }
        val idle = checkNotNull(glyph())
        val idleInk = checkNotNull(glyph(exact = true))
        val point = Offset(513f, 315f)
        fun mouse(type: PointerEventType, position: Offset) {
            scene.sendPointerEvent(type, position, type = PointerType.Mouse, timeMillis = frame / 1_000_000L,
                buttons = PointerButtons(isPrimaryPressed = type != PointerEventType.Release),
                button = if (type == PointerEventType.Move) null else PointerButton.Primary)
        }
        mouse(PointerEventType.Press, point)
        mouse(PointerEventType.Move, point + Offset(2f, 0f))
        repeat(8) { draw().close() }
        val heldInk = glyph(exact = true)
        check(heldInk == idleInk) { "The queue trigger moved before opening: idle=$idleInk, held=$heldInk" }
        val pulled = point - Offset(36f, 0f)
        mouse(PointerEventType.Move, pulled)
        repeat(3) { draw().close() }
        check(checkNotNull(glyph()).center.x < idle.center.x - 6) { "The closed queue glyph should follow a drag" }
        mouse(PointerEventType.Release, pulled)
        repeat(36) { draw().close() }
        check(popups.current == null && glyph(exact = true) == idleInk) {
            "A released queue drag should return the icon to its resting position without opening the popup"
        }
        mouse(PointerEventType.Press, point)
        mouse(PointerEventType.Release, point)
        val opening = List(12) {
            val bounds = glyph()
            bounds?.takeIf { popups.current?.sourceHidden == true }
        }.filterNotNull()
        check(popups.current?.let { it.expanded && it.sourceHidden } == true && opening.isNotEmpty()) {
            "The popup did not take over the queue glyph"
        }
        check(opening.all { kotlin.math.abs(it.center.x - idle.center.x) <= 1 && kotlin.math.abs(it.center.y - idle.center.y) <= 1 }) {
            "The queue glyph moved during popup opening: idle=$idle, opening=$opening"
        }
    } finally {
        scene.close()
    }
}

private fun verifyGlassBackdrop() {
    val popups = PlayerGlassPopups()
    val dark = mutableStateOf(true)
    val swapped = mutableStateOf(false)
    popups.show(PlayerGlassPopupEntry("Glass") {}.apply {
        atPointer = true
        anchor = IntRect(80, 60, 81, 61)
        width = 200.dp
        expanded = true
        content = { Box(Modifier.size(100.dp)) }
    })
    val scene = ImageComposeScene(width = 360, height = 240) {
        val backdrop = rememberLayerBackdrop()
        Box(Modifier.fillMaxSize().playerGlassBackdrop(backdrop).drawBehind {
            drawRect(if (swapped.value) Color.Red else Color.Blue)
            drawRect(if (swapped.value) Color.Blue else Color.Red, Offset(98f, 0f), Size(82f, size.height))
        })
        CompositionLocalProvider(LocalPlayerGlassDark provides dark.value) {
            PlayerGlassPopupHost(popups, backdrop, reducedMotion = true)
        }
    }
    try {
        var time = 0L
        fun render() = scene.render(time.also { time += 16_666_667L })
        repeat(4) { render().close() }
        for (night in listOf(true, false)) {
            dark.value = night
            for (reverse in listOf(false, true)) {
                swapped.value = reverse
                render().close()
                render().use { image ->
                    Bitmap.makeFromImage(image).use { pixels ->
                        fun tint(x: Int): Int {
                            val rgb = pixels.getColor(x, 118)
                            val redMinusBlue = (rgb ushr 16 and 255) - (rgb and 255)
                            return if (reverse) -redMinusBlue else redMinusBlue
                        }
                        val left = tint(140)
                        val right = tint(230)
                        check(left in 60..160 && right in -160..-60) {
                            "Glass must tint and preserve the live backdrop: dark=$night reversed=$reverse tints=$left,$right"
                        }
                        // The left rim lies over blue but bends the inset red stripe towards the edge.
                        check(tint(83) > 20) { "Missing rim refraction: tint=${tint(83)}" }
                    }
                }
            }
        }
    } finally { scene.close() }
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
                    frost = { 2f }, opacity = { .8f }, clipResult = { true },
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
