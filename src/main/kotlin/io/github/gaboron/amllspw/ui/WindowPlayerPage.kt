package io.github.gaboron.amllspw.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/** Measure the empty mount while collapsed. Both pages use the same ownership state. */
@Composable
internal fun WindowPlayerPage(expanded: Boolean, reducedMotion: Boolean, windowSize: IntSize, mounted: Boolean,
    onMount: () -> Unit, onUnmount: () -> Unit, windowVisible: Boolean = true, onClosed: () -> Unit = {},
    content: @Composable (Boolean) -> Unit) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var wasVisible by remember { mutableStateOf(true) }
    val release by rememberUpdatedState(onUnmount)
    DisposableEffect(Unit) { onDispose { release() } }
    SideEffect {
        wasVisible = windowVisible
        if (!mounted && viewport.width > 0 && viewport.height > 0 && windowSize.width > 0 && windowSize.height > 0 &&
            viewport.width >= windowSize.width - 1 && viewport.height >= windowSize.height - 1) {
            onMount()
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }) {
        // Keep scaffold ownership while disposing the drawing subtree and its frame producers.
        if (mounted && windowVisible) {
            WindowPlayerAnimation(expanded, reducedMotion, initiallyExpanded = !wasVisible && expanded,
                onClosed = onClosed, content = content)
        } else if (!expanded) SideEffect(onClosed)
    }
}

@Composable
internal fun WindowPlayerAnimation(expanded: Boolean, reducedMotion: Boolean,
    initiallyExpanded: Boolean = false, onClosed: () -> Unit = {},
    content: @Composable (Boolean) -> Unit) {
    val visibility = remember { MutableTransitionState(initiallyExpanded) }
    visibility.targetState = expanded
    if (!expanded && visibility.isIdle) SideEffect(onClosed)
    val enter = if (reducedMotion) EnterTransition.None else
        fadeIn(tween(240)) + slideInVertically(tween(300, easing = FastOutSlowInEasing)) { (it * .08f).roundToInt() }
    val exit = if (reducedMotion) ExitTransition.None else
        fadeOut(tween(210)) + slideOutVertically(tween(210, easing = FastOutSlowInEasing)) { (it * .08f).roundToInt() }
    AnimatedVisibility(visibility, modifier = Modifier.fillMaxSize(), enter = enter, exit = exit) {
        content(expanded && visibility.currentState)
    }
}
