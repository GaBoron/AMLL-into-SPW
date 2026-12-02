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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import kotlin.math.roundToInt

/** Keep viewport constraints through the transition so controls lay out once at full size. */
@Composable
internal fun WindowPlayerPage(expanded: Boolean, reducedMotion: Boolean, modifier: Modifier = Modifier,
    content: @Composable (Boolean) -> Unit) {
    val visibility = remember { MutableTransitionState(false) }
    visibility.targetState = expanded
    val enter = if (reducedMotion) EnterTransition.None else
        fadeIn(tween(240)) + slideInVertically(tween(300, easing = FastOutSlowInEasing)) { (it * .08f).roundToInt() }
    val exit = if (reducedMotion) ExitTransition.None else
        fadeOut(tween(210)) + slideOutVertically(tween(210, easing = FastOutSlowInEasing)) { (it * .08f).roundToInt() }
    AnimatedVisibility(visibility, modifier = modifier.fillMaxSize(), enter = enter, exit = exit) {
        content(expanded && visibility.currentState)
    }
}
