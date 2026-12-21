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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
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
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.roundToIntRect
import kotlin.math.abs
import kotlin.math.roundToInt

// The host may already draw just a spacer. Pause recurring work without removing the page.
internal val LocalPlayerVisible = compositionLocalOf { true }

internal data class WindowFrameInsets(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val isZero: Boolean get() = left == 0 && top == 0 && right == 0 && bottom == 0

    companion object {
        val Zero = WindowFrameInsets(0, 0, 0, 0)
    }
}

internal enum class WindowPlayerMountStatus { MOUNTED, BLOCKED }

internal data class WindowPlayerMountDecision(
    val status: WindowPlayerMountStatus,
    val actual: IntRect,
    val expected: IntRect,
    val usedFallbackInsets: Boolean = false,
)

internal fun windowPlayerExpectedBounds(windowSize: IntSize, insets: WindowFrameInsets): IntRect? {
    if (windowSize.width <= 0 || windowSize.height <= 0) return null
    if (insets.left < 0 || insets.top < 0 || insets.right < 0 || insets.bottom < 0) return null
    val right = windowSize.width - insets.right
    val bottom = windowSize.height - insets.bottom
    if (right <= insets.left || bottom <= insets.top) return null
    return IntRect(insets.left, insets.top, right, bottom)
}

/**
 * Compare the measured mount rect against the host window's usable content rect in the same root
 * coordinate system. Keep the 1px rounding margin; allow a 2px upward top slack only when using
 * Win32 maximized border metrics as a fallback (Salt UI subtracts 2px from top).
 */
internal fun windowPlayerCoversContent(actual: IntRect, expected: IntRect, topInsetSlack: Int = 1): Boolean =
    actual.width > 0 && actual.height > 0 && expected.width > 0 && expected.height > 0 &&
        abs(actual.left - expected.left) <= 1 &&
        abs(actual.right - expected.right) <= 1 &&
        abs(actual.bottom - expected.bottom) <= 1 &&
        actual.top in (expected.top - topInsetSlack)..(expected.top + 1)

@Composable
internal fun VisiblePlayerEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    if (LocalPlayerVisible.current) LaunchedEffect(*keys, block = block)
}

/** Measure the empty mount while collapsed. Both pages use the same ownership state. */
@Composable
internal fun WindowPlayerPage(expanded: Boolean, reducedMotion: Boolean, windowSize: IntSize, mounted: Boolean,
    onMount: () -> Unit, onUnmount: () -> Unit, windowVisible: Boolean = true, onClosed: () -> Unit = {},
    fallbackFrameInsets: () -> WindowFrameInsets? = { null },
    onMountDecision: (WindowPlayerMountDecision) -> Unit = {},
    content: @Composable (Boolean) -> Unit) {
    var actualBounds by remember { mutableStateOf<IntRect?>(null) }
    var consumedInsets by remember { mutableStateOf(WindowInsets(0, 0, 0, 0)) }
    val reportedStatus = remember { arrayOfNulls<WindowPlayerMountStatus>(1) }
    val release by rememberUpdatedState(onUnmount)
    val reportDecision by rememberUpdatedState(onMountDecision)
    DisposableEffect(Unit) { onDispose { release() } }

    // Read layout and ancestor window insets only while unmounted so post-mount resizes stay quiet.
    if (!mounted) {
        val actual = actualBounds
        if (actual != null && actual.width > 0 && actual.height > 0 &&
            windowSize.width > 0 && windowSize.height > 0) {
            val density = LocalDensity.current
            val layoutDirection = LocalLayoutDirection.current
            val consumed = WindowFrameInsets(
                left = consumedInsets.getLeft(density, layoutDirection),
                top = consumedInsets.getTop(density),
                right = consumedInsets.getRight(density, layoutDirection),
                bottom = consumedInsets.getBottom(density),
            )
            val primaryExpected = windowPlayerExpectedBounds(windowSize, consumed)
            val decision = when {
                primaryExpected != null && windowPlayerCoversContent(actual, primaryExpected) ->
                    WindowPlayerMountDecision(
                        WindowPlayerMountStatus.MOUNTED, actual, primaryExpected, usedFallbackInsets = false,
                    )
                consumed.isZero -> {
                    val fallback = fallbackFrameInsets()?.takeUnless { it.isZero }
                    val fallbackExpected = fallback?.let { windowPlayerExpectedBounds(windowSize, it) }
                    if (fallbackExpected != null &&
                        windowPlayerCoversContent(actual, fallbackExpected, topInsetSlack = 2)) {
                        WindowPlayerMountDecision(
                            WindowPlayerMountStatus.MOUNTED, actual, fallbackExpected, usedFallbackInsets = true,
                        )
                    } else {
                        (fallbackExpected ?: primaryExpected)?.let { expected ->
                            WindowPlayerMountDecision(
                                WindowPlayerMountStatus.BLOCKED, actual, expected,
                                usedFallbackInsets = fallbackExpected != null,
                            )
                        }
                    }
                }
                else -> primaryExpected?.let { expected ->
                    WindowPlayerMountDecision(
                        WindowPlayerMountStatus.BLOCKED, actual, expected, usedFallbackInsets = false,
                    )
                }
            }
            if (decision != null) {
                if (decision.status == WindowPlayerMountStatus.MOUNTED) {
                    SideEffect {
                        onMount()
                        if (reportedStatus[0] != WindowPlayerMountStatus.MOUNTED) {
                            reportedStatus[0] = WindowPlayerMountStatus.MOUNTED
                            reportDecision(decision)
                        }
                    }
                } else if (reportedStatus[0] != WindowPlayerMountStatus.BLOCKED) {
                    SideEffect {
                        reportedStatus[0] = WindowPlayerMountStatus.BLOCKED
                        reportDecision(decision)
                    }
                }
            }
        }
    }
    Box(
        Modifier.fillMaxSize()
            .onConsumedWindowInsetsChanged { consumedInsets = it }
            .onGloballyPositioned { coordinates ->
                if (!coordinates.isAttached) return@onGloballyPositioned
                val next = coordinates.boundsInRoot().roundToIntRect()
                if (actualBounds != next) actualBounds = next
            },
    ) {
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
