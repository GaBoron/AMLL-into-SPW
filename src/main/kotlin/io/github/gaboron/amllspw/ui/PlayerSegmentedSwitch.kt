package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

@Composable
internal fun PlayerSettingTitle(title: String, detail: String, ink: Color) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).padding(top = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicText(title, Modifier.weight(1f), style = TextStyle(ink, 14.sp, FontWeight.SemiBold),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicText(detail, Modifier.fillMaxWidth(.5f).wrapContentWidth(Alignment.End),
            style = TextStyle(ink.copy(alpha = .65f), 12.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal data class PlayerSegment(val text: String, val label: String = text, val size: Int = 12,
    val weight: FontWeight = FontWeight.Medium, val enabled: Boolean = true)

@Composable
internal fun AnimatedPlayerSwitch(segments: List<PlayerSegment>, selected: Int, ink: Color,
    modifier: Modifier, enabled: Boolean, reducedMotion: Boolean, onChange: (Int) -> Unit) {
    val position by animateFloatAsState(selected.toFloat(), if (reducedMotion) snap() else tween(260))
    PlayerSegmentedSwitch(segments, selected, position.coerceIn(0f, segments.lastIndex.toFloat()),
        ink, modifier, enabled, onChange)
}

/** The queue couples this position to its list transition. Settings can animate it independently. */
@Composable
internal fun PlayerSegmentedSwitch(segments: List<PlayerSegment>, selected: Int, position: Float, ink: Color,
    modifier: Modifier = Modifier, enabled: Boolean = true, onChange: (Int) -> Unit) {
    Box(modifier.height(44.dp).selectableGroup()) {
        val badApple = LocalBadApple.current
        Canvas(Modifier.matchParentSize()) {
            val height = 30.dp.toPx()
            val inset = 2.dp.toPx()
            val width = size.width / segments.size
            if (width <= inset * 2f) return@Canvas
            val top = (size.height - height) / 2f
            drawRoundRect(ink.copy(alpha = .07f), Offset(0f, top), Size(size.width, height), CornerRadius(height / 2f))
            drawRoundRect(if (badApple) ink else ink.copy(alpha = .16f), Offset(inset + position * width, top + inset),
                Size(width - inset * 2f, height - inset * 2f), CornerRadius(height / 2f - inset),
                style = if (badApple) Stroke(1.5.dp.toPx()) else Fill)
        }
        val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
        Row(Modifier.fillMaxSize()) {
            segments.forEachIndexed { index, segment ->
                var focused by remember { mutableStateOf(false) }
                val color = ink.copy(alpha = if (!segment.enabled) .35f else 1f - .37f * abs(index - position).coerceAtMost(1f))
                Box(Modifier.weight(1f).fillMaxHeight().onFocusChanged { focused = it.isFocused }
                    .selectable(index == selected, interactionSource = null, indication = null,
                        enabled = enabled && segment.enabled, role = Role.Tab, onClick = { if (index != selected) onChange(index) })
                    .semantics { contentDescription = segment.label }, contentAlignment = Alignment.Center) {
                    if (focused && keyboard) Box(Modifier.fillMaxWidth().height(30.dp).padding(horizontal = 2.dp)
                        .border(1.dp, color.copy(alpha = .65f), CircleShape))
                    BasicText(segment.text, Modifier.padding(horizontal = 3.dp),
                        style = TextStyle(color, segment.size.sp, segment.weight), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        autoSize = remember(segment.size) { TextAutoSize.StepBased(9.sp, segment.size.sp, .5.sp) })
                }
            }
        }
    }
}
