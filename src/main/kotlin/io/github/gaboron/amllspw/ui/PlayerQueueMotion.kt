package io.github.gaboron.amllspw.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.floor

internal const val queueOrderMotionMillis = 260
internal const val queueResizeMillis = 240
internal val queueScrollbarGutter = 9.dp
private const val queueOrderStaggerMillis = 14
private const val queueOrderStaggerRows = 13
private const val queueOrderPaneMillis = queueOrderMotionMillis + queueOrderStaggerMillis * queueOrderStaggerRows

internal fun AnimatedContentTransitionScope<PlayerQueue?>.queueBodyTransition(reducedMotion: Boolean) =
    if (!reducedMotion && initialState?.original?.isNotEmpty() == true && targetState?.original?.isEmpty() == true) {
        val enter = fadeIn(tween(170, delayMillis = 55)) + slideInVertically(tween(225)) { it / 4 }
        val exit = fadeOut(tween(175)) + slideOutVertically(tween(210)) { -it / 12 }
        (enter togetherWith exit).using(SizeTransform { _, _ -> tween(queueResizeMillis) })
    } else {
        (EnterTransition.None togetherWith ExitTransition.None).using(null)
    }

internal suspend fun LazyListState.animateQueueLocate(index: Int, pulse: Animatable<Float, AnimationVector1D>) {
    pulse.snapTo(0f)
    val layout = layoutInfo
    val visible = layout.visibleItemsInfo.firstOrNull { it.index == index }
    val rowSize = layout.visibleItemsInfo.firstOrNull()?.size ?: 0
    if (visible == null || visible.offset < layout.viewportStartOffset ||
        visible.offset + visible.size > layout.viewportEndOffset) {
        val centerOffset = (layout.viewportSize.height - rowSize).coerceAtLeast(0) / 2
        animateScrollToItem(index, scrollOffset = -centerOffset)
    }
    pulse.animateTo(1f, tween(120))
    pulse.animateTo(0f, tween(440))
}

/** Animate at pane level so the outgoing lazy list lives until its last visible row has left. */
@Composable
internal fun AnimatedVisibilityScope.queueOrderPhase(): State<Float> = transition.animateFloat(
    transitionSpec = { tween(queueOrderPaneMillis, easing = LinearEasing) },
    label = "Queue row slide phase",
) { state ->
    when (state) {
        EnterExitState.PreEnter -> -1f
        EnterExitState.Visible -> 0f
        EnterExitState.PostExit -> 1f
    }
}

internal fun Modifier.queueOrderSlide(phase: State<Float>, direction: Int, list: LazyListState, index: Int): Modifier =
    graphicsLayer {
        val fraction = phase.value
        translationX = if (fraction == 0f) 0f else {
            val row = (index - list.firstVisibleItemIndex).coerceIn(0, queueOrderStaggerRows)
            val elapsed = (if (fraction < 0f) 1f + fraction else fraction) * queueOrderPaneMillis
            val progress = ((elapsed - row * queueOrderStaggerMillis) / queueOrderMotionMillis).coerceIn(0f, 1f)
            val distance = FastOutSlowInEasing.transform(progress)
            (if (fraction < 0f) 1f - distance else distance) * direction * (size.width + queueScrollbarGutter.toPx())
        }
    }

internal fun Modifier.queueOrderSwipe(actual: Boolean, onChange: (Boolean) -> Unit): Modifier =
    pointerInput(actual) {
        var distance = 0f
        val threshold = 46.dp.toPx()
        detectHorizontalDragGestures(
            onDragStart = { distance = 0f },
            onDragEnd = {
                if (!actual && distance < -threshold) onChange(true)
                if (actual && distance > threshold) onChange(false)
            },
        ) { _, delta -> distance += delta }
    }

@Composable
internal fun rememberQueueScrollMomentum(list: LazyListState, enabled: Boolean, rowHeight: Float): FloatState {
    val momentum = remember(list) { mutableFloatStateOf(0f) }
    LaunchedEffect(list, enabled, rowHeight) {
        if (!enabled) {
            momentum.floatValue = 0f
            return@LaunchedEffect
        }
        fun position() = list.firstVisibleItemIndex * rowHeight + list.firstVisibleItemScrollOffset
        snapshotFlow { list.isScrollInProgress }.collectLatest { scrolling ->
            if (!scrolling && momentum.floatValue == 0f) return@collectLatest
            var lastTime = withFrameNanos { it }
            var lastPosition = position()
            do {
                withFrameNanos { now ->
                    val elapsed = ((now - lastTime) / 1_000_000_000f).coerceIn(.001f, .05f)
                    val next = position()
                    momentum.floatValue = scrollEdgeMomentum(momentum.floatValue, next - lastPosition, elapsed,
                        rowHeight, scrolling)
                    lastPosition = next
                    lastTime = now
                }
            } while (scrolling || abs(momentum.floatValue) >= .01f)
            momentum.floatValue = 0f
        }
    }
    return momentum
}

internal fun queueScrollRowShift(
    list: LazyListState, index: Int, rowHeight: Float, momentum: Float, wheelAnchor: Float?, stretch: Float,
): Float {
    val amount = momentum * (1f - (abs(stretch) / rowHeight).coerceAtMost(1f))
    if (amount == 0f) return stretch
    val scrollOffset = list.firstVisibleItemScrollOffset.toFloat()
    val center = (index - list.firstVisibleItemIndex + .5f) * rowHeight - scrollOffset
    val viewport = list.layoutInfo.viewportSize.height.toFloat()
    val anchorShift = wheelAnchor?.let { queueWheelAnchorShift(it, scrollOffset, viewport, rowHeight, amount) } ?: 0f
    return stretch + scrollEdgeOffset(center, viewport, rowHeight, amount) - anchorShift
}

/** Pin the row's text area and blend between rows across their padding. */
internal fun queueWheelAnchorShift(pointerY: Float, scrollOffset: Float, viewport: Float, rowHeight: Float,
    momentum: Float): Float {
    val y = pointerY.coerceIn(0f, viewport)
    val center = (floor((y + scrollOffset) / rowHeight) + .5f) * rowHeight - scrollOffset
    val offset = scrollEdgeOffset(center, viewport, rowHeight, momentum)
    val distance = (y - center) / rowHeight
    val blend = ((abs(distance) - .33f) / .34f).coerceIn(0f, .5f)
    if (blend == 0f) return offset
    val neighbor = center + if (distance < 0f) -rowHeight else rowHeight
    return offset + (scrollEdgeOffset(neighbor, viewport, rowHeight, momentum) - offset) * blend
}

internal fun Modifier.queueScrollInput(
    anchor: MutableState<Float?>, list: LazyListState, overscroll: PlayerQueueOverscroll,
): Modifier = pointerInput(anchor, list, overscroll) {
    try {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press) anchor.value = null
                overscroll.touch(event.changes.any {
                    it.pressed && (it.type == PointerType.Touch || it.type == PointerType.Stylus || it.type == PointerType.Eraser)
                })
                if (event.type == PointerEventType.Scroll) {
                    val wheel = event.changes.firstOrNull {
                        it.type == PointerType.Mouse && it.scrollDelta.y != 0f
                    }
                    if (wheel != null) {
                        anchor.value = wheel.position.y
                        // Desktop wheel scrolling declines new events directed out of an already reached edge.
                        val outward = if (wheel.scrollDelta.y > 0f) !list.canScrollForward else !list.canScrollBackward
                        if (!wheel.isConsumed && outward && overscroll.wheelAtEdge(-wheel.scrollDelta.y * 32.dp.toPx())) {
                            wheel.consume()
                        }
                    }
                }
            }
        }
    } finally {
        anchor.value = null
        overscroll.touch(false)
    }
}
