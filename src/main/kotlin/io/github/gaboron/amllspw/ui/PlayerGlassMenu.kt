// SPDX-License-Identifier: AGPL-3.0-only AND GPL-3.0-only
// Menu metrics and row feedback adapted from Prism UI popup.dart and press_region.dart, revision 63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private class GlassMenuViewport(var coordinates: LayoutCoordinates? = null)

private val LocalGlassMenuViewport = staticCompositionLocalOf<GlassMenuViewport?> { null }

@Composable
internal fun PlayerGlassMenu(active: Boolean = true, scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit) {
    val viewport = remember { GlassMenuViewport() }
    CompositionLocalProvider(LocalGlassMenuViewport provides viewport) {
        Column(Modifier.fillMaxWidth().onGloballyPositioned { viewport.coordinates = it }
            .verticalScroll(scroll, enabled = active && scroll.maxValue > 0), content = content)
    }
}

@Composable
internal fun PlayerGlassMenuItem(enabled: Boolean = true, onClick: () -> Unit, modifier: Modifier = Modifier,
    onClickLabel: String? = null, opensSubmenu: Boolean = false, isSubmenuHeader: Boolean = false,
    content: @Composable () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    val focused by interactions.collectIsFocusedAsState()
    val focus = LocalFocusManager.current
    val press = LocalGlassPress.current
    val viewport = LocalGlassMenuViewport.current
    val currentClick by rememberUpdatedState(onClick)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOpener by rememberUpdatedState(opensSubmenu)
    val currentHeader by rememberUpdatedState(isSubmenuHeader)
    val row = remember(viewport) {
        GlassPressRow({ viewport?.coordinates }, { currentEnabled }, { currentOpener }, { currentHeader }) {
            currentClick()
        }
    }
    DisposableEffect(press, row) {
        press?.add(row)
        onDispose { press?.remove(row) }
    }
    val dark = LocalPlayerGlassDark.current
    val badApple = LocalBadApple.current
    val ink = if (dark) Color.White else Color.Black
    val pressedInk = if (dark) Color(0x40cccccc) else Color(0x66bcbcbc)
    val overlay by animateFloatAsState(
        when {
            !enabled -> 0f
            focused -> 0x1f / 255f
            hovered -> 0x0a / 255f
            else -> 0f
        },
        if (LocalPlayerGlassReducedMotion.current) snap() else tween(50),
    )
    Box(modifier.fillMaxWidth().onGloballyPositioned { row.coordinates = it }.clip(RoundedCornerShape(12.dp))
        .drawBehind {
            val pressed = press?.isPressed(row) == true && enabled
            if (badApple && (pressed || overlay > 0f)) {
                drawRoundRect(ink, cornerRadius = CornerRadius(12.dp.toPx()),
                    style = Stroke(if (pressed) 4.dp.toPx() else 2.dp.toPx()))
            } else if (pressed) drawRect(pressedInk)
            else if (overlay > 0f) drawRect(ink.copy(alpha = overlay))
        }
        .onPreviewKeyEvent {
            if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                Key.DirectionDown -> focus.moveFocus(FocusDirection.Next)
                Key.DirectionUp -> focus.moveFocus(FocusDirection.Previous)
                else -> false
            }
        }.clickable(interactionSource = interactions, indication = null, enabled = enabled,
            onClickLabel = onClickLabel, onClick = onClick)
        .heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart) { content() }
}

@Composable
internal fun PlayerGlassMenuText(text: String, enabled: Boolean = true, checked: Boolean? = null) {
    val color = if (LocalPlayerGlassDark.current) Color.White else Color(0xff202020)
    Row(Modifier.semantics { if (checked != null) toggleableState =
        if (checked) androidx.compose.ui.state.ToggleableState.On else androidx.compose.ui.state.ToggleableState.Off },
        verticalAlignment = Alignment.CenterVertically) {
        if (checked != null) BasicText(if (checked) "✓" else "", Modifier.width(28.dp),
            style = TextStyle(color = color, fontSize = 18.sp))
        BasicText(text, style = TextStyle(color = color.copy(alpha = if (enabled) 1f else .4f), fontSize = 16.sp))
    }
}

@Composable
internal fun PlayerGlassMenuDivider() {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp)
        .background(if (LocalPlayerGlassDark.current) Color.White.copy(alpha = .12f) else Color.Black.copy(alpha = .1f)))
}
