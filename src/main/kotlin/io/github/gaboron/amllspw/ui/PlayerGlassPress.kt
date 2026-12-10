// SPDX-License-Identifier: AGPL-3.0-only AND GPL-3.0-only
// Press behavior adapted from Prism UI popup.dart and navigation_dock.dart, revision 63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.toSize
import io.github.gaboron.amllspw.timeline.SpringMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

internal val LocalGlassPress = staticCompositionLocalOf<GlassPress?> { null }

private val pressSpring = spring<Float>(.593f, 311f, .001f)

internal class GlassPressRow(
    val viewport: () -> LayoutCoordinates?,
    val enabled: () -> Boolean,
    val opensSubmenu: () -> Boolean,
    val isHeader: () -> Boolean,
    val click: () -> Unit,
) {
    var coordinates: LayoutCoordinates? = null

    fun contains(card: LayoutCoordinates, point: Offset): Boolean {
        val viewport = viewport()?.takeIf { it.isAttached } ?: return false
        val row = coordinates?.takeIf { it.isAttached } ?: return false
        val local = viewport.localPositionOf(card, point)
        return Rect(Offset.Zero, viewport.size.toSize()).contains(local) &&
            viewport.localBoundingBoxOf(row).contains(local)
    }
}

/** One selection gesture spans the rows of a popup, including a submenu opened by dwelling. */
internal class GlassPress(
    private val scope: CoroutineScope,
    private val density: Float,
    private val reducedMotion: Boolean,
) {
    private val rows = linkedSetOf<GlassPressRow>()
    private val lift = Animatable(0f)
    private val pullX = SpringMotion()
    private val pullY = SpringMotion()
    private var pull by mutableStateOf(Offset.Zero)
    private var liftJob: Job? = null
    private var pullJob: Job? = null
    private var dwell: Job? = null
    private var held = false
    private var landed by mutableStateOf(false)
    private var lifted = false
    private var pullTarget = Offset.Zero
    private var selected by mutableStateOf<GlassPressRow?>(null)
    private var card: LayoutCoordinates? = null
    var visible = false
        set(value) {
            field = value
            if (!value && held) finish()
        }
    var settled = false

    fun add(row: GlassPressRow) { rows.add(row) }
    fun remove(row: GlassPressRow) {
        rows.remove(row)
        if (selected === row) select(null)
    }

    fun isPressed(row: GlassPressRow): Boolean =
        visible && (selected === row || (landed && row.isHeader()))

    private fun rowAt(point: Offset): GlassPressRow? {
        val card = card?.takeIf { visible && it.isAttached } ?: return null
        return rows.lastOrNull { it.enabled() && it.contains(card, point) }
    }

    private fun select(row: GlassPressRow?) {
        if (selected === row) return
        selected = row
        dwell?.cancel()
        if (row?.opensSubmenu() != true) return
        dwell = scope.launch {
            delay(400)
            if (selected !== row || !held || !visible || !row.enabled()) return@launch
            landed = true
            selected = null
            row.click()
        }
    }

    private fun start(point: Offset): Boolean {
        if (held) return false
        val row = rowAt(point) ?: return false
        held = true
        configurePull(stiffness = 2742f, dampingRatio = 1f)
        if (settled) swell()
        select(row)
        return true
    }

    private fun move(point: Offset) {
        val row = rowAt(point)
        if (landed && row?.isHeader() != true) landed = false
        if (!landed) select(row)
        val card = card ?: return
        if (!settled || reducedMotion) return
        if (!lifted) swell()
        val width = card.size.width.toFloat()
        val height = card.size.height.toFloat()
        val limit = minOf(width, height) * (7f / 32f)
        if (limit <= 0f) return
        val outside = point - Offset(point.x.coerceIn(0f, width), point.y.coerceIn(0f, height))
        fun resisted(distance: Float): Float = distance * (.55f * limit / (limit + .55f * abs(distance)))
        track(Offset(resisted(outside.x), resisted(outside.y)))
    }

    private fun swell() {
        if (reducedMotion) return
        lifted = true
        liftJob?.cancel()
        liftJob = scope.launch {
            lift.animateTo(1f, pressSpring)
            // Finish the rise even when the pointer releases before the first animation frame.
            if (!held) lift.animateTo(0f, pressSpring)
        }
    }

    private fun track(target: Offset) {
        if (target == pullTarget) return
        pullTarget = target
        if (pullJob?.isActive == true || pull == target) return
        // Pointer input only retargets the existing springs. A busy drag may deliver
        // several moves per frame, so keep the frame clock and momentum across events.
        pullJob = scope.launch {
            var previous = withFrameNanos { it }
            do {
                withFrameNanos { now ->
                    val elapsed = (now - previous) / 1_000_000_000f
                    previous = now
                    pull = Offset(pullX.stepPull(pullTarget.x, elapsed), pullY.stepPull(pullTarget.y, elapsed))
                }
            } while (pull != pullTarget || pullX.velocity != 0f || pullY.velocity != 0f)
        }
    }

    private fun configurePull(stiffness: Float, dampingRatio: Float) {
        val damping = 2f * sqrt(stiffness) * dampingRatio
        pullX.configure(stiffness, damping)
        pullY.configure(stiffness, damping)
    }

    private fun SpringMotion.stepPull(target: Float, elapsed: Float): Float {
        update(target, elapsed)
        if (abs(value - target) < .05f && abs(velocity) < .5f) snap(target)
        return value
    }

    private fun finish(point: Offset? = null) {
        val picked = if (point != null && !landed) rowAt(point) else null
        held = false
        landed = false
        select(null)
        if (lifted) {
            lifted = false
            configurePull(stiffness = 311f, dampingRatio = .593f)
            track(Offset.Zero)
            if (lift.value >= .975f) {
                liftJob?.cancel()
                liftJob = scope.launch { lift.animateTo(0f, pressSpring) }
            }
        }
        picked?.click?.invoke()
    }

    fun input(): Modifier = Modifier.onGloballyPositioned { card = it }.pointerInput(this) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            if (!start(down.position)) return@awaitEachGesture
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed || !visible || event.changes.any { it.id != down.id && it.pressed }) break
                    if (!change.pressed) {
                        // Claim only the release. A scrollable menu or child control can claim movement first.
                        change.consume()
                        finish(change.position)
                        break
                    }
                    if (change.position != change.previousPosition) move(change.position)
                    if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == down.id && it.isConsumed }) break
                }
            } finally {
                if (held) finish()
            }
        }
    }

    fun surface(): Modifier = Modifier.graphicsLayer {
        if (size.minDimension <= 0f) return@graphicsLayer
        val swell = 1f + lift.value * minOf(.25f, 16f * density / size.maxDimension)
        val stretch = pull
        scaleX = swell * (1f + .5f * abs(stretch.x) / size.width)
        scaleY = swell * (1f + .5f * abs(stretch.y) / size.height)
        translationX = stretch.x
        translationY = stretch.y
    }
}
