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
    onMount: () -> Unit, onUnmount: () -> Unit, content: @Composable (Boolean) -> Unit) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val release by rememberUpdatedState(onUnmount)
    DisposableEffect(Unit) { onDispose { release() } }
    SideEffect {
        if (!mounted && viewport.width > 0 && viewport.height > 0 && windowSize.width > 0 && windowSize.height > 0 &&
            viewport.width >= windowSize.width - 1 && viewport.height >= windowSize.height - 1) {
            onMount()
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }) {
        if (mounted) WindowPlayerAnimation(expanded, reducedMotion, content)
    }
}

@Composable
internal fun WindowPlayerAnimation(expanded: Boolean, reducedMotion: Boolean,
    content: @Composable (Boolean) -> Unit) {
    val visibility = remember { MutableTransitionState(false) }
    visibility.targetState = expanded
    val enter = if (reducedMotion) EnterTransition.None else
        fadeIn(tween(240)) + slideInVertically(tween(300, easing = FastOutSlowInEasing)) { (it * .08f).roundToInt() }
    val exit = if (reducedMotion) ExitTransition.None else
        fadeOut(tween(210)) + slideOutVertically(tween(210, easing = FastOutSlowInEasing)) { (it * .08f).roundToInt() }
    AnimatedVisibility(visibility, modifier = Modifier.fillMaxSize(), enter = enter, exit = exit) {
        content(expanded && visibility.currentState)
    }
}
