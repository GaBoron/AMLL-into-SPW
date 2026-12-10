// SPDX-License-Identifier: AGPL-3.0-only AND GPL-3.0-only
// Press behavior adapted from Prism UI popup.dart and navigation_dock.dart, revision 63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

internal val LocalGlassPress = staticCompositionLocalOf<GlassPress?> { null }

private val pressSpring = spring<Float>(.593f, 311f, .001f)
private val trackSpring = spring<Offset>(1f, 2742f)
private val releaseSpring = spring<Offset>(.593f, 311f)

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
    private val pull = Animatable(Offset.Zero, Offset.VectorConverter)
    private var liftJob: Job? = null
    private var pullJob: Job? = null
    private var dwell: Job? = null
    private var held = false
    private var carried = false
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
        pullJob?.cancel()
        pullJob = scope.launch {
            pull.animateTo(target, if (held) trackSpring else releaseSpring)
        }
    }

    private fun finish(point: Offset? = null) {
        val picked = if (point != null && !landed) rowAt(point) else null
        held = false
        carried = false
        landed = false
        select(null)
        if (lifted) {
            lifted = false
            track(Offset.Zero)
            if (lift.value >= .975f) {
                liftJob?.cancel()
                liftJob = scope.launch { lift.animateTo(0f, pressSpring) }
            }
        }
        picked?.click?.invoke()
    }

    // The source and popup can live in different Compose layers or native windows.
    fun carry(screen: Offset) {
        if (held && !carried) return
        val card = card?.takeIf { visible && it.isAttached } ?: return
        val local = card.screenToLocal(screen)
        if (local.isSpecified) {
            held = true
            carried = true
            move(local)
        }
    }

    fun releaseCarried(screen: Offset?) {
        if (!carried && (held || screen == null)) return
        val local = screen?.let { point -> card?.takeIf { it.isAttached }?.screenToLocal(point) }
        finish(local?.takeIf { it.isSpecified })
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
        val stretch = pull.value
        scaleX = swell * (1f + .5f * abs(stretch.x) / size.width)
        scaleY = swell * (1f + .5f * abs(stretch.y) / size.height)
        translationX = stretch.x
        translationY = stretch.y
    }
}

@Composable
internal fun Modifier.glassMenuOpener(
    entry: PlayerGlassPopupEntry,
    enabled: Boolean,
    open: () -> Unit,
): Modifier {
    if (!enabled) return this
    val position = remember(entry) { GlassOpenerPosition() }
    val onOpen by rememberUpdatedState(open)
    return onGloballyPositioned { position.coordinates = it }.pointerInput(entry) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            if (entry.expanded || (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed)) {
                return@awaitEachGesture
            }
            down.consume()
            val slop = if (down.type == PointerType.Mouse) 1.dp.toPx() else viewConfiguration.touchSlop
            var moved = false
            entry.sourcePressed = true
            try {
                onOpen()
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                    change.consume()
                    val screen = position.coordinates?.takeIf { it.isAttached }?.localToScreen(change.position)
                        ?.takeIf { it.isSpecified }
                    moved = moved || (change.position - down.position).getDistance() > slop
                    if (!change.pressed) {
                        entry.press?.releaseCarried(screen?.takeIf { moved })
                        break
                    }
                    if (moved && screen != null && change.position != change.previousPosition) entry.press?.carry(screen)
                }
            } finally {
                if (moved) entry.press?.releaseCarried(null)
                entry.sourcePressed = false
            }
        }
    }
}

private class GlassOpenerPosition(var coordinates: LayoutCoordinates? = null)
