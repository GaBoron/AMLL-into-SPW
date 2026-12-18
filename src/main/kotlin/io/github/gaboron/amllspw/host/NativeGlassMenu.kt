@file:OptIn(androidx.compose.runtime.InternalComposeApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.host

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.popup.PopupMenuScope
import io.github.gaboron.amllspw.ui.*

// Keep self-interactive controls out of the menu's press-and-drag row selection.
private class SubmenuControls(val content: @Composable (Boolean) -> Unit) : Modifier.Element

internal fun PopupMenuScope.glassSubmenu(title: String, content: @Composable (active: Boolean) -> Unit) {
    submenu(text = { PlayerGlassMenuText(title) }, modifier = SubmenuControls(content)) {}
}

/** Draws the host's menu entries using the rebuilt player's glass rows and submenu transitions. */
@Composable
internal fun NativeGlassMenu(builder: PopupMenuScope.() -> Unit, dismiss: () -> Unit) {
    var path by remember { mutableStateOf(emptyList<MenuStep>()) }
    val root = NativeMenuEntries.read(builder)
    val pages = mutableListOf(GlassMenuPage(emptyList<Int>(), MenuPage(root)))
    var rows = root
    for ((depth, step) in path.withIndex()) {
        val owner = rows.getOrNull(step.index) ?: break
        rows = owner.children()?.get() ?: break
        val levelPath = path.take(depth + 1)
        pages += GlassMenuPage(levelPath.map(MenuStep::index), MenuPage(rows, owner, levelPath), step.trigger)
    }
    PlayerGlassSubmenus(pages, onReturnTo = { depth -> path = path.take(depth) }) { (items, owner, levelPath), level, state ->
        val scroll = rememberScrollState()
        PlayerGlassMenu(state.active, scroll) {
            if (owner != null) {
                MenuRow(owner, state.acceptsBack, state.placeHeader { scroll.value },
                    opensSubmenu = !state.active, isSubmenuHeader = true,
                    rotation = { 90f * state.unfoldProgress().coerceIn(0f, 1f) },
                    onClickLabel = if (state.active) "返回上一级" else "展开子菜单", onClick = {
                        path = if (state.active) levelPath.dropLast(1) else levelPath
                    })
            }
            Column(Modifier.graphicsLayer { alpha = GlassSubmenuMotion.items(state.unfoldProgress()) }) {
                if (owner != null) {
                    PlayerGlassMenuDivider()
                    (owner.modifier() as? SubmenuControls)?.content?.invoke(state.active)
                }
                items.forEachIndexed { index, row ->
                    if (row.text() == null) PlayerGlassMenuDivider()
                    else {
                        val coordinates = remember { MenuRowCoordinates() }
                        MenuRow(row, state.active, Modifier.onGloballyPositioned { coordinates.value = it }
                            .graphicsLayer { alpha = if (state.covers(index)) 0f else 1f },
                            opensSubmenu = row.children() != null) {
                            if (row.children() != null) path = levelPath + MenuStep(index, level.trigger(coordinates.value, index))
                            else {
                                if (row.closeOnClick()) dismiss()
                                row.action()?.invoke()
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class MenuStep(val index: Int, val trigger: GlassMenuTrigger?)
private data class MenuPage(
    val rows: List<NativeMenuEntries.Row>,
    val owner: NativeMenuEntries.Row? = null,
    val path: List<MenuStep> = emptyList(),
)
private class MenuRowCoordinates(var value: LayoutCoordinates? = null)

@Composable
private fun MenuRow(row: NativeMenuEntries.Row, active: Boolean, modifier: Modifier,
    rotation: () -> Float = { 0f }, onClickLabel: String? = null,
    opensSubmenu: Boolean = false, isSubmenuHeader: Boolean = false, onClick: () -> Unit) {
    val checked = row.checked()
    val selection = if (checked == null) Modifier else Modifier.semantics {
        toggleableState = ToggleableState(checked)
    }
    PlayerGlassMenuItem(active && row.enabled(), onClick, modifier.then(row.modifier()).then(selection),
        onClickLabel, opensSubmenu, isSubmenuHeader) {
        Row(Modifier.graphicsLayer { alpha = if (row.enabled()) 1f else .4f },
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                val icon = row.icon()
                if (icon != null) icon.invoke(currentComposer, 0)
                else if (checked == true) NativeMenuCheck()
            }
            Box(Modifier.weight(1f)) { row.text().invoke(currentComposer, 0) }
            if (checked != null && row.icon() != null) Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (checked) NativeMenuCheck()
            }
            row.trailing()?.invoke(currentComposer, 0)
            if (row.children() != null) Box(Modifier.graphicsLayer { rotationZ = rotation() }) {
                PlayerGlassMenuText("›")
            }
        }
    }
}

@Composable
private fun NativeMenuCheck() {
    val color = if (LocalPlayerGlassDark.current) Color.White else Color(0xff202020)
    Canvas(Modifier.size(16.dp)) {
        val width = size.width
        val joint = Offset(width * .42f, width * .71f)
        drawLine(color, Offset(width * .16f, width * .45f), joint, 1.9.dp.toPx(), StrokeCap.Round)
        drawLine(color, joint, Offset(width * .86f, width * .26f), 1.9.dp.toPx(), StrokeCap.Round)
    }
}
