package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntSize

/** Measure the empty mount while collapsed. Both pages use the same ownership state. */
@Composable
internal fun WindowPlayerPage(expanded: Boolean, reducedMotion: Boolean, windowSize: IntSize, mounted: Boolean,
    onMount: () -> Unit, onUnmount: () -> Unit, dockInWindow: Rect? = null, content: @Composable (Boolean) -> Unit) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val release by rememberUpdatedState(onUnmount)
    DisposableEffect(Unit) { onDispose { release() } }
    SideEffect {
        if (!mounted && viewport.width > 0 && viewport.height > 0 && windowSize.width > 0 && windowSize.height > 0 &&
            viewport.width >= windowSize.width - 1 && viewport.height >= windowSize.height - 1) {
            onMount()
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }
        .onGloballyPositioned { origin = it.positionInWindow() }) {
        if (mounted) WindowPlayerAnimation(expanded, reducedMotion, viewport, dockInWindow, { origin }, content)
    }
}

@Composable
private fun WindowPlayerAnimation(expanded: Boolean, reducedMotion: Boolean, viewport: IntSize,
    dockInWindow: Rect?, origin: () -> Offset,
    content: @Composable (Boolean) -> Unit) {
    // The animation belongs to the window mount. Closing can remove the page
    // without removing the state that drives its next opening.
    val motion = remember { Animatable(0f) }
    val shader = if (reducedMotion) null else playerGenieShader.rememberValue()
    LaunchedEffect(expanded, reducedMotion) {
        val target = if (expanded) 1f else 0f
        if (reducedMotion) motion.snapTo(target)
        else motion.animateTo(target, tween(400, easing = FastOutSlowInEasing))
    }
    val hasVisibleFrame by remember { derivedStateOf { motion.value > 0f } }
    val fullyOpen by remember { derivedStateOf { motion.value == 1f } }
    if (expanded || (!reducedMotion && hasVisibleFrame)) {
        // Hold the origin for the entire round trip. The host moves the mini cover during its own sheet animation.
        val dock = remember(viewport) { dockInWindow }
        val interactive = expanded && (reducedMotion || fullyOpen)
        val input = if (interactive) Modifier else Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
        Box(Modifier.fillMaxSize().then(input).playerGenieMotion(
            progress = { if (reducedMotion) 1f else motion.value },
            effect = shader,
            dock = { dock?.translate(-origin()) },
        )) {
            content(interactive)
        }
    }
}
