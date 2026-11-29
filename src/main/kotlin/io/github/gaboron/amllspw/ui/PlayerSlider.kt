// SPDX-License-Identifier: AGPL-3.0-only
// BouncingSlider styling and gestures ported from react-full at 832bad5f16ec2a7f96d06707ef927c9a4d3713d3.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.tanh

internal const val PLAYER_SPECTRUM_HEIGHT_DP = 60f
internal const val PLAYER_SPECTRUM_PEAK_DP = 47.4f
private const val SLIDER_SETTLE_THRESHOLD = .001f

/** Eight-pixel resting rail, twenty-pixel hover rail, no separate thumb, and a soft twelve-pixel edge bounce. */
@Composable
internal fun PlayerSlider(value: Float, enabled: Boolean, label: String, reducedMotion: Boolean,
    modifier: Modifier = Modifier, gestureKey: Any? = Unit,
    spectrum: PlayerSpectrumMotion? = null,
    formatValue: (Float) -> String = { "${(it * 100).toInt()}%" },
    displayedValue: Float = value,
    onPreview: (Float?) -> Unit = {}, onCommit: (Float) -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    var settling by remember { mutableStateOf(false) }
    var overshoot by remember { mutableFloatStateOf(0f) }
    val preview by rememberUpdatedState(onPreview)
    val commit by rememberUpdatedState(onCommit)
    val height by animateFloatAsState(if (dragging || hovered) 20f else 8f,
        if (reducedMotion) snap() else if (dragging || hovered) tween(280) else spring(.42f, 200f))
    val fill by animateFloatAsState(displayedValue.coerceIn(0f, 1f),
        if (reducedMotion || !(dragging || settling)) snap()
        else spring(dampingRatio = .88f, stiffness = 2500f, visibilityThreshold = SLIDER_SETTLE_THRESHOLD),
        finishedListener = { settling = false })
    val bounce by animateFloatAsState(if (reducedMotion) 0f else overshoot,
        if (reducedMotion) snap() else spring(.72f, 420f))
    val color = LocalPlayerColor.current
    val ink = LocalImmersiveControlInk.current
    val density = LocalDensity.current
    var width by remember { mutableIntStateOf(0) }
    var bubbleWidth by remember { mutableIntStateOf(0) }
    Box(modifier.fillMaxWidth().height(if (spectrum != null) PLAYER_SPECTRUM_HEIGHT_DP.dp else 24.dp)
        .zIndex(if (dragging) 1f else 0f).onSizeChanged { width = it.width }) {
        Canvas(Modifier.fillMaxSize().hoverable(interactions, enabled).pointerInput(enabled, gestureKey, reducedMotion) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    dragging = true
                    var position = (down.position.x / size.width).coerceIn(0f, 1f)
                    preview(position)
                    var released = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // Compose cancels a removed pointer node with consumed up changes.
                            // Only an actual release may commit a seek or volume change.
                            if (change.isConsumed) break
                            if (event.changes.count { it.pressed } > 1) break
                            val raw = change.position.x / size.width
                            position = raw.coerceIn(0f, 1f)
                            overshoot = when { raw < 0 -> tanh(raw * 2) * 12; raw > 1 -> tanh((raw - 1) * 2) * 12; else -> 0f }
                            preview(position)
                            change.consume()
                            if (!change.pressed) { released = true; break }
                        }
                        if (released) commit(position)
                    } finally {
                        // Keep the visual spring alive on release without feeding its lag back into playback.
                        settling = released && !reducedMotion && abs(fill - position) > SLIDER_SETTLE_THRESHOLD
                        dragging = false
                        overshoot = 0f
                        preview(null)
                    }
                }
            }.onKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) false else when (event.key) {
                    Key.DirectionLeft -> { commit((value - .01f).coerceAtLeast(0f)); true }
                    Key.DirectionRight -> { commit((value + .01f).coerceAtMost(1f)); true }
                    else -> false
                }
            }.focusable(enabled).semantics {
                contentDescription = label
                stateDescription = formatValue(value)
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(0f, 1f), 0f..1f)
                if (!enabled) disabled()
                setProgress { if (enabled) { commit(it.coerceIn(0f, 1f)); true } else false }
            }.graphicsLayer { translationX = bounce.dp.toPx() }) {
            val visualFill = fill.coerceIn(0f, 1f)
            if (spectrum != null) {
                val step = size.width / spectrum.bands
                val barWidth = (step * .62f).coerceAtMost(5.dp.toPx())
                for (band in 0 until spectrum.bands) {
                    val level = spectrum.level(band)
                    val barHeight = (3f + level * (PLAYER_SPECTRUM_PEAK_DP - 3f)).dp.toPx()
                    val lit = (visualFill * spectrum.bands - band).coerceIn(0f, 1f)
                    val tint = if (ink != null && enabled) lerp(Color(ink.rail), color, lit)
                    else color.copy(alpha = if (enabled) .30f + .62f * lit else .16f)
                    drawRoundRect(tint,
                        topLeft = androidx.compose.ui.geometry.Offset(step * (band + .5f) - barWidth / 2f, (size.height - barHeight) / 2f),
                        size = Size(barWidth, barHeight), cornerRadius = CornerRadius(barWidth / 2f))
                }
                return@Canvas
            }
            val railHeight = height.dp.toPx()
            val top = (size.height - railHeight) / 2
            val bounds = androidx.compose.ui.geometry.Rect(0f, top, size.width, top + railHeight)
            val path = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(bounds, CornerRadius(railHeight / 2))) }
            clipPath(path) {
                drawRect(if (ink != null && enabled) Color(ink.rail) else color.copy(alpha = if (enabled) .149f else .08f))
                drawRect(if (ink != null && enabled) color else color.copy(alpha = if (enabled) .65f else .1f),
                    size = Size(size.width * visualFill, size.height))
            }
        }
        AnimatedVisibility(dragging, modifier = Modifier.align(Alignment.TopStart).requiredHeight(34.dp).offset {
            IntOffset((width * fill.coerceIn(0f, 1f) + bounce.dp.toPx() - bubbleWidth / 2f).toInt()
                .coerceIn(0, (width - bubbleWidth).coerceAtLeast(0)),
                with(density) { (-40).dp.roundToPx() })
        }, enter = fadeIn(tween(if (reducedMotion) 0 else 100)), exit = fadeOut(tween(if (reducedMotion) 0 else 180))) {
            BasicText(formatValue(displayedValue), Modifier.onSizeChanged { bubbleWidth = it.width }
                .background(ink?.let { Color(it.bubble) } ?: Color(0xff252525), RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 7.dp),
                style = TextStyle(color = ink?.let { Color(it.bubbleText) } ?: Color.White, fontSize = 14.sp))
        }
    }
}
