// SPDX-License-Identifier: AGPL-3.0-only
// BouncingSlider styling and gestures ported from react-full at 832bad5f16ec2a7f96d06707ef927c9a4d3713d3.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.tanh

internal const val PLAYER_SPECTRUM_HEIGHT_DP = 60f
internal const val PLAYER_SPECTRUM_PEAK_DP = 47.4f

internal object PlayerBubbleStyle {
    val height = 34.dp
    val inset = height + 6.dp
    val radius = 10.dp
    val padding = 12.dp
    val text = TextStyle(fontSize = 14.sp)
}

/** Eight-pixel resting rail, twenty-pixel hover rail, no separate thumb, and a soft twelve-pixel edge bounce. */
@Composable
internal fun PlayerSlider(value: Float, enabled: Boolean, label: String, reducedMotion: Boolean,
    modifier: Modifier = Modifier, gestureKey: Any? = Unit,
    cancelOnSecondaryPress: Boolean = false,
    spectrum: PlayerSpectrumMotion? = null,
    formatValue: (Float) -> String = { "${(it * 100).toInt()}%" },
    previewText: String? = null,
    showBubble: Boolean = true,
    readOnly: Boolean = false,
    displayedValue: Float = value,
    stage: PlayerStage = PlayerStage.DEFAULT,
    onPreview: (Float?) -> Unit = {}, onCommit: (fraction: Float, shift: Boolean) -> Unit) {
    val frost = enabled && LocalFrostedControls.current
    val adjustable = enabled && !readOnly
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    var cancelledFrom by remember { mutableStateOf<Float?>(null) }
    val returnFrom = cancelledFrom
    val playbackBlend = if (returnFrom != null && !reducedMotion) {
        val blend = remember(returnFrom) { Animatable(0f) }
        // Blend into the live playback value so incoming samples never restart the return.
        LaunchedEffect(blend) { blend.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
        blend
    } else null
    var overshoot by remember { mutableFloatStateOf(0f) }
    val preview by rememberUpdatedState(onPreview)
    val commit by rememberUpdatedState(onCommit)
    val currentDisplay by rememberUpdatedState(displayedValue)
    val height by animateFloatAsState(if (dragging || hovered) 20f else 8f,
        if (reducedMotion) snap() else if (dragging || hovered) tween(280) else spring(.42f, 200f))
    val bounce by animateFloatAsState(overshoot, if (reducedMotion) snap() else spring(.35f, 300f))
    // Move the bubble and the lit rail together. The number still reports the applied gain.
    val motion = if (readOnly && !reducedMotion) animateFloatAsState(
        displayedValue, spring(dampingRatio = .64f, stiffness = 600f, visibilityThreshold = .001f),
    ) else null
    val color = LocalPlayerColor.current
    val ink = LocalImmersiveControlInk.current
    val badApple = LocalBadApple.current
    Box(modifier.fillMaxWidth().height(if (spectrum != null) PLAYER_SPECTRUM_HEIGHT_DP.dp else 24.dp)
        .zIndex(if (dragging) 1f else 0f)) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { translationX = bounce.dp.toPx() }
            .frostedControl(enabled)
            .hoverable(interactions, adjustable).pointerInput(adjustable, gestureKey, cancelOnSecondaryPress) {
                if (!adjustable) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val primaryMouseDrag = cancelOnSecondaryPress && down.type == PointerType.Mouse
                    if (primaryMouseDrag &&
                        (!currentEvent.buttons.isPrimaryPressed || currentEvent.buttons.isSecondaryPressed)) {
                        return@awaitEachGesture
                    }
                    down.consume()
                    cancelledFrom = null
                    dragging = true
                    try {
                        preview((down.position.x / size.width).coerceIn(0f, 1f))
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // Compose cancels a removed pointer node with consumed up changes.
                            // Only an actual release may commit a seek or volume change.
                            if (change.isConsumed) break
                            if (event.changes.count { it.pressed } > 1) break
                            if (primaryMouseDrag && event.buttons.isSecondaryPressed) {
                                change.consume()
                                cancelledFrom = currentDisplay
                                // awaitEachGesture waits for all buttons to be released before accepting a new down.
                                break
                            }
                            val raw = change.position.x / size.width
                            val position = raw.coerceIn(0f, 1f)
                            overshoot = when { raw < 0 -> tanh(raw * 2) * 12; raw > 1 -> tanh((raw - 1) * 2) * 12; else -> 0f }
                            preview(position)
                            change.consume()
                            val released = if (primaryMouseDrag) {
                                event.type == PointerEventType.Release && !event.buttons.isPrimaryPressed
                            } else !change.pressed
                            if (released) commit(position, event.keyboardModifiers.isShiftPressed)
                            if (released || !change.pressed) break
                        }
                    } finally {
                        dragging = false
                        overshoot = 0f
                        preview(null)
                    }
                }
            }.onKeyEvent { event ->
                if (!adjustable || event.type != KeyEventType.KeyDown) false else when (event.key) {
                    Key.DirectionLeft -> { commit((value - .01f).coerceAtLeast(0f), false); true }
                    Key.DirectionRight -> { commit((value + .01f).coerceAtMost(1f), false); true }
                    else -> false
                }
            }.focusable(adjustable).semantics {
                contentDescription = label
                stateDescription = formatValue(value)
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(0f, 1f), 0f..1f)
                if (!enabled) disabled()
                if (!readOnly) setProgress { if (enabled) { commit(it.coerceIn(0f, 1f), false); true } else false }
            }) {
            if (spectrum != null) {
                val position = motion?.value ?: value
                val step = size.width / spectrum.bands
                val barWidth = (step * .62f).coerceAtMost(5.dp.toPx())
                for (band in 0 until spectrum.bands) {
                    val level = spectrum.level(band)
                    val barHeight = (3f + level * (PLAYER_SPECTRUM_PEAK_DP - 3f)).dp.toPx()
                    val lit = (position * spectrum.bands - band).coerceIn(0f, 1f)
                    val tint = when {
                        badApple -> color
                        frost -> color.copy(alpha = .5f + .5f * lit)
                        ink != null && enabled -> lerp(Color(ink.spectrumRail), color, lit)
                        else -> color.copy(alpha = if (enabled) .38f + .54f * lit else .16f)
                    }
                    val width = if (badApple) barWidth * (.32f + .68f * lit) else barWidth
                    drawRoundRect(tint,
                        topLeft = androidx.compose.ui.geometry.Offset(step * (band + .5f) - width / 2f, (size.height - barHeight) / 2f),
                        size = Size(width, barHeight), cornerRadius = CornerRadius(width / 2f))
                }
                return@Canvas
            }
            val railHeight = height.dp.toPx()
            val top = (size.height - railHeight) / 2
            val bounds = androidx.compose.ui.geometry.Rect(0f, top, size.width, top + railHeight)
            val path = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(bounds, CornerRadius(railHeight / 2))) }
            val railProgress = if (returnFrom != null && playbackBlend != null) {
                displayedValue + (returnFrom - displayedValue) * (1f - playbackBlend.value)
            } else motion?.value ?: displayedValue
            if (stage != PlayerStage.DEFAULT && enabled && !badApple) {
                drawStageProgress(stage, railProgress.coerceIn(0f, 1f), railHeight)
                return@Canvas
            }
            clipPath(path) {
                if (frost) {
                    drawRect(color.copy(alpha = .5f))
                    drawRect(color, size = Size(size.width * railProgress.coerceIn(0f, 1f), size.height))
                    return@clipPath
                }
                if (badApple) drawPath(path, color, style = Stroke(2.dp.toPx()))
                else drawRect(if (ink != null && enabled) Color(ink.rail) else color.copy(alpha = if (enabled) .27f else .08f))
                drawRect(if (ink != null && enabled) color else color.copy(alpha = if (enabled) .82f else .1f),
                    size = Size(size.width * railProgress.coerceIn(0f, 1f), size.height))
            }
        }
        AnimatedVisibility((dragging || readOnly) && showBubble, modifier = Modifier.align(Alignment.TopStart)
            .requiredHeight(PlayerBubbleStyle.height).offset(y = -PlayerBubbleStyle.inset),
            enter = fadeIn(tween(if (reducedMotion) 0 else 100)), exit = fadeOut(tween(if (reducedMotion) 0 else 180))) {
            if (returnFrom == null) {
                SliderBubble(formatValue(displayedValue), previewText, reducedMotion) {
                    motion?.value ?: displayedValue
                }
            }
        }
    }
}

@Composable
private fun SliderBubble(value: String, text: String?, reducedMotion: Boolean, progress: () -> Float) {
    val ink = LocalImmersiveControlInk.current
    val style = PlayerBubbleStyle.text.copy(color = ink?.let { Color(it.bubbleText) } ?: Color.White)
    Row(Modifier.layout { measurable, constraints ->
        // Position with this frame's animated width so the bubble stays inside both rail edges.
        val bubble = measurable.measure(constraints.copy(minWidth = 0))
        val width = constraints.maxWidth
        layout(width, bubble.height) {
            val x = (width * progress() - bubble.width / 2f).toInt()
            bubble.place(x.coerceIn(0, width - bubble.width), 0)
        }
    }.fillMaxHeight()
        .background(ink?.let { Color(it.bubble) } ?: Color(0xff252525), RoundedCornerShape(PlayerBubbleStyle.radius))
        .padding(horizontal = PlayerBubbleStyle.padding), verticalAlignment = Alignment.CenterVertically) {
        BasicText(value, style = style, maxLines = 1, softWrap = false)
        val motion = if (reducedMotion) Modifier else Modifier.animateContentSize(tween(160, easing = FastOutSlowInEasing))
        Box(Modifier.fillMaxHeight().then(motion), contentAlignment = Alignment.CenterStart) {
            if (text != null) BasicText(" · $text", style = style, maxLines = 1, softWrap = false,
                overflow = TextOverflow.Ellipsis)
        }
    }
}
