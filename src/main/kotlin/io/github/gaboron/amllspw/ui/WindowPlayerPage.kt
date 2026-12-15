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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.CoroutineScope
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

// The host may already draw just a spacer. Pause recurring work without removing the page.
internal val LocalPlayerVisible = compositionLocalOf { true }

@Composable
internal fun VisiblePlayerEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    if (LocalPlayerVisible.current) LaunchedEffect(*keys, block = block)
}

/** Measure the empty mount while collapsed. Both pages use the same ownership state. */
@Composable
internal fun WindowPlayerPage(expanded: Boolean, reducedMotion: Boolean, windowSize: IntSize, mounted: Boolean,
    onMount: () -> Unit, onUnmount: () -> Unit, windowVisible: Boolean = true, onClosed: () -> Unit = {},
    content: @Composable (Boolean) -> Unit) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val release by rememberUpdatedState(onUnmount)
    DisposableEffect(Unit) { onDispose { release() } }
    // Read the measured size during composition so the first layout can trigger mounting on its own.
    if (!mounted && viewport.width > 0 && viewport.height > 0 && windowSize.width > 0 && windowSize.height > 0 &&
        viewport.width >= windowSize.width - 1 && viewport.height >= windowSize.height - 1) {
        SideEffect(onMount)
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }) {
        if (mounted) {
            CompositionLocalProvider(LocalPlayerVisible provides windowVisible) {
                // Restore an already expanded sheet immediately. Animate subsequent opens.
                WindowPlayerAnimation(expanded, reducedMotion, initiallyExpanded = expanded,
                    onClosed = onClosed, content = content)
            }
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
