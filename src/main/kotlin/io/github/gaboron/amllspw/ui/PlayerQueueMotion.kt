package io.github.gaboron.amllspw.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.exp

internal const val queueOrderMotionMillis = 260
internal val queueScrollbarGutter = 9.dp
private const val queueOrderStaggerMillis = 14
private const val queueOrderStaggerRows = 8
private const val queueOrderPaneMillis = queueOrderMotionMillis + queueOrderStaggerMillis * queueOrderStaggerRows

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
internal fun rememberQueueScrollLag(list: LazyListState, enabled: Boolean, rowHeight: Float, limit: Float): FloatState {
    val lag = remember(list) { mutableFloatStateOf(0f) }
    LaunchedEffect(list, enabled, rowHeight, limit) {
        if (!enabled) {
            lag.floatValue = 0f
            return@LaunchedEffect
        }
        fun position() = list.firstVisibleItemIndex * rowHeight + list.firstVisibleItemScrollOffset
        snapshotFlow { list.isScrollInProgress }.collectLatest { scrolling ->
            if (!scrolling && abs(lag.floatValue) < .15f) return@collectLatest
            var lastTime = withFrameNanos { it }
            var lastPosition = position()
            do {
                withFrameNanos { now ->
                    val elapsed = ((now - lastTime) / 1_000_000_000f).coerceIn(.001f, .05f)
                    val next = position()
                    val target = if (scrolling) ((next - lastPosition) / elapsed * .014f).coerceIn(-limit, limit) else 0f
                    val blend = 1f - exp(-elapsed / .045f)
                    lag.floatValue += (target - lag.floatValue) * blend
                    lastPosition = next
                    lastTime = now
                }
            } while (scrolling || abs(lag.floatValue) >= .15f)
            lag.floatValue = 0f
        }
    }
    return lag
}

/** The rows trailing the scroll direction lag the most, while the list keeps its natural scroll distance. */
internal fun Modifier.queueScrollLag(list: LazyListState, index: Int, lag: FloatState, rowHeight: Float): Modifier =
    graphicsLayer {
        val amount = lag.floatValue
        translationY = if (amount == 0f) 0f else {
            val center = (index - list.firstVisibleItemIndex + .5f) * rowHeight - list.firstVisibleItemScrollOffset
            val fraction = (center / list.layoutInfo.viewportSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
            amount * if (amount > 0f) fraction else 1f - fraction
        }
    }
