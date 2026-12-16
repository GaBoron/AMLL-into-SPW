// SPDX-License-Identifier: AGPL-3.0-only AND GPL-3.0-only
// Submenu motion adapted from Prism UI popup.dart, revision 63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.boundingRect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import kotlin.math.PI
import kotlin.math.roundToInt

internal class PlayerGlassSubmenuHost(val backdrop: Backdrop, val expanded: () -> Boolean, val settled: () -> Boolean) {
    var topBounds by mutableStateOf<Rect?>(null)
    var topOutline: (() -> RoundRect)? = null
    val drawCardStack: Boolean get() = topBounds != null && expanded() && settled()
}

internal val LocalPlayerGlassSubmenuHost = staticCompositionLocalOf<PlayerGlassSubmenuHost?> { null }
internal val LocalPlayerGlassReducedMotion = staticCompositionLocalOf { false }

internal data class GlassMenuTrigger(val bounds: Rect, val id: Any? = null)
internal data class GlassMenuPage<T>(val key: Any, val data: T, val trigger: GlassMenuTrigger? = null)
internal class GlassMenuLayerState(val active: Boolean, val acceptsBack: Boolean,
    val unfoldProgress: () -> Float, private val covered: Any?, private val coverOpacity: () -> Float,
    private val headerOrigin: () -> Rect? = { null }) {
    fun covers(id: Any): Boolean = covered == id
    fun openerOpacity(id: Any): Float = if (covered == id) 1f - coverOpacity() else 1f

    fun placeHeader(scrollOffset: () -> Int): Modifier = Modifier.layout { measurable, constraints ->
        val opener = headerOrigin()
        if (opener == null || !constraints.hasBoundedWidth) {
            val row = measurable.measure(constraints)
            layout(row.width, row.height) { row.place(0, 0) }
        } else {
            val width = constraints.maxWidth
            val bounds = GlassSubmenuMotion.header(opener, width, scrollOffset(), unfoldProgress())
            val rowWidth = constraints.constrainWidth(bounds.width.roundToInt())
            val row = measurable.measure(constraints.copy(minWidth = rowWidth, maxWidth = rowWidth))
            layout(width, row.height) {
                row.placeWithLayer(0, 0) {
                    translationX = bounds.left
                    translationY = bounds.top
                }
            }
        }
    }
}

internal class GlassMenuLevel {
    var coordinates: LayoutCoordinates? = null
    var left by mutableIntStateOf(0)
    var top by mutableIntStateOf(0)

    fun trigger(row: LayoutCoordinates?, id: Any? = null): GlassMenuTrigger? {
        val card = coordinates ?: return null
        if (!card.isAttached || row?.isAttached != true) return null
        return GlassMenuTrigger(card.localBoundingBoxOf(row, clipBounds = false), id)
    }
}

internal object GlassSubmenuMotion {
    // Prism specifies duration and bounce. Compose's spring uses stiffness and damping ratio.
    private fun stiffness(seconds: Float) = (2 * PI / seconds).let { (it * it).toFloat() }
    val unfold = spring(.85f, stiffness(.42f), .001f)
    val fold = spring(1f, stiffness(.34f), .001f)

    // Fade the glass rim and restore custom extension controls near the opener.
    fun handoff(progress: Float): Float {
        val amount = (progress / .14f).coerceIn(0f, 1f)
        return amount * amount * (3f - 2f * amount)
    }

    fun items(progress: Float) = ((progress - .05f) / .35f).coerceIn(0f, 1f)
    fun parentScale(depth: Int, progress: Float) = (1f - .05f * distance(depth, progress)).coerceAtLeast(.65f)
    fun parentDim(depth: Int, progress: Float) = (.2f * distance(depth, progress)).coerceAtMost(.4f)
    fun parentShadow(depth: Int, progress: Float) = (1f - distance(depth, progress) / 3f).coerceAtLeast(1f / 6f)

    fun parentOutline(card: Rect, openerTop: Float, scale: Float, density: Float): RoundRect {
        val pivot = Offset(card.right, openerTop.coerceIn(card.top, card.bottom))
        return RoundRect(Rect(pivot + (card.topLeft - pivot) * scale, pivot + (card.bottomRight - pivot) * scale),
            CornerRadius(24f * density * scale))
    }

    private fun distance(depth: Int, progress: Float) = (depth - 1 + progress.coerceIn(0f, 1f)).coerceAtLeast(0f)

    private fun widthProgress(progress: Float) = (progress / .3f).coerceIn(0f, 1f)

    // Lay out the same label and arrow at the opener's width on the last folding frame.
    fun header(origin: Rect, width: Int, scrollOffset: Int, progress: Float): Rect {
        val horizontal = lerp(origin, Rect(0f, origin.top, width.toFloat(), origin.bottom), widthProgress(progress))
        val y = (origin.top + scrollOffset) * (1f - progress.coerceIn(0f, 1f))
        return horizontal.translate(Offset(0f, y - horizontal.top))
    }

    fun outline(origin: Rect, card: Rect, progress: Float, density: Float): RoundRect {
        fun mix(start: Float, end: Float, amount: Float) = start + (end - start) * amount
        val width = widthProgress(progress)
        val top = mix(origin.top, card.top, progress)
        val rect = Rect(mix(origin.left, card.left, width), top,
            mix(origin.right, card.right, width), mix(origin.bottom, card.bottom, progress).coerceAtLeast(top + 1f))
        return RoundRect(rect, CornerRadius(mix(12f, 24f, progress).coerceAtLeast(0f) * density))
    }

    fun stackExtent(parent: Int, full: Int, progress: Float): Int =
        parent + ((full - parent) * progress.coerceIn(0f, 1f)).roundToInt()
}

/** Keeps the parent laid out while the top card unfolds from its opener or folds back to it. */
@Composable
internal fun <T> PlayerGlassSubmenus(pages: List<GlassMenuPage<T>>,
    onReturnTo: (Int) -> Unit,
    content: @Composable (data: T, level: GlassMenuLevel, state: GlassMenuLayerState) -> Unit) {
    val returnTo by rememberUpdatedState(onReturnTo)
    val host = LocalPlayerGlassSubmenuHost.current
    val reducedMotion = LocalPlayerGlassReducedMotion.current
    val density = LocalDensity.current.density
    val inset = with(LocalDensity.current) { 8.dp.roundToPx() }
    val maxGrowth = with(LocalDensity.current) { 40.dp.roundToPx() }
    val progress = remember { Animatable(1f) }
    val keys = pages.map { it.key }
    val latest = remember { mutableMapOf<Any, GlassMenuPage<T>>() }
    var mounted by remember { mutableStateOf(keys) }
    var animatedKey by remember { mutableStateOf<Any?>(null) }
    var speed by remember { mutableFloatStateOf(0f) }
    val phase = { if (animatedKey != null && animatedKey == mounted.lastOrNull()) progress.value else 1f }
    val desired = pages.associateBy { it.key }
    SideEffect {
        latest.putAll(desired)
        latest.keys.retainAll(mounted.toSet() + keys)
    }
    DisposableEffect(host) { onDispose {
        host?.topBounds = null
        host?.topOutline = null
    } }
    LaunchedEffect(keys, reducedMotion) {
        if (reducedMotion || mounted.firstOrNull() != keys.firstOrNull()) {
            progress.snapTo(1f)
            mounted = keys
            animatedKey = null
            speed = 0f
            return@LaunchedEffect
        }
        val common = mounted.zip(keys).takeWhile { (old, next) -> old == next }.size
        while (mounted.size > common) {
            animatedKey = mounted.last()
            progress.animateTo(0f, GlassSubmenuMotion.fold, speed) { speed = velocity }
            mounted = mounted.dropLast(1)
            progress.snapTo(1f)
            speed = 0f
        }
        if (mounted.size < keys.size) {
            progress.snapTo(0f)
            animatedKey = keys.last()
            mounted = keys
        }
        if (animatedKey == mounted.lastOrNull()) {
            progress.animateTo(1f, GlassSubmenuMotion.unfold, speed) { speed = velocity }
        }
        animatedKey = null
        speed = 0f
    }

    val visible = mounted.mapNotNull { desired[it] ?: latest[it] }
    val geometry = remember(mounted) { mounted.associateWith { GlassMenuLevel() } }
    val dark = LocalPlayerGlassDark.current
    Layout(content = {
        visible.forEachIndexed { index, page -> key(page.key) {
            val level = geometry.getValue(page.key)
            val trigger = page.trigger
            val parent = visible.getOrNull(index - 1)?.let { geometry.getValue(it.key) }
            val child = visible.getOrNull(index + 1)
            val top = child == null
            val openerTop = child?.trigger?.bounds?.top ?: 0f
            val depth = visible.lastIndex - index
            val interactive = top && host?.expanded?.invoke() != false
            val unfolding = { if (top && parent != null) phase() else 1f }
            val openerOffset = {
                if (parent == null) Offset.Zero else Offset((parent.left - level.left).toFloat(),
                    (parent.top - level.top).toFloat())
            }
            val state = GlassMenuLayerState(interactive && page.key == keys.lastOrNull(), interactive,
                unfolding, child?.trigger?.id,
                coverOpacity = { if (depth == 1) GlassSubmenuMotion.handoff(phase()) else 1f },
                headerOrigin = { trigger?.bounds?.translate(openerOffset() - Offset(inset.toFloat(), inset.toFloat())) })
            var size by remember { mutableStateOf(IntSize.Zero) }
            val frame: (Rect) -> RoundRect = { bounds ->
                if (parent != null && top && host?.expanded?.invoke() != false) {
                    val source = trigger?.bounds ?: Rect(inset.toFloat(), inset.toFloat(),
                        (bounds.right - inset).coerceAtLeast(inset.toFloat()), inset + 44f * density)
                    GlassSubmenuMotion.outline(source.translate(openerOffset()), bounds, phase(), density)
                } else RoundRect(bounds, CornerRadius(24f * density))
            }
            Box(Modifier.fillMaxWidth().onGloballyPositioned { level.coordinates = it }
                .onSizeChanged { size = it }
                .then(if (interactive) Modifier else Modifier.clearAndSetSemantics {}), propagateMinConstraints = true) {
                if (host?.drawCardStack == true) {
                    // Move the glass edges in window coordinates so the sampled background stays at full scale.
                    val glassFrame: (Rect) -> RoundRect = if (top) frame else { bounds ->
                        GlassSubmenuMotion.parentOutline(bounds, openerTop,
                            GlassSubmenuMotion.parentScale(depth, phase()), density)
                    }
                    GlassSubmenuPane(host.backdrop, dark, size, glassFrame,
                        optics = { (unfolding() / .35f).coerceIn(0f, 1f) },
                        opacity = { GlassSubmenuMotion.handoff(unfolding()) },
                        shadow = { if (top) unfolding().coerceIn(0f, 1f) else GlassSubmenuMotion.parentShadow(depth, phase()) })
                }
                Box(Modifier.graphicsLayer {
                    if (!top) {
                        val scale = GlassSubmenuMotion.parentScale(depth, phase())
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(1f, (openerTop / this.size.height.coerceAtLeast(1f)).coerceIn(0f, 1f))
                    }
                    if (host?.drawCardStack == true) {
                        val outline = frame(Rect(Offset.Zero, this.size))
                        shape = GenericShape { _, _ -> addRoundRect(outline) }
                        clip = true
                    }
                }.drawWithContent {
                    drawContent()
                    if (!top && host?.drawCardStack == true) drawRect(if (dark) Color.Black else Color.White,
                        alpha = GlassSubmenuMotion.parentDim(depth, phase()))
                }, propagateMinConstraints = true) {
                    // Keep padding in the hit area and shield inactive rows inside the scaled card clip.
                    if (top && parent != null) {
                        // Catch taps in empty space before they reach a card underneath.
                        Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures {} })
                    }
                    Box(Modifier.padding(8.dp), propagateMinConstraints = true) {
                        content(page.data, level, state)
                    }
                    if (!top && host?.drawCardStack == true) {
                        Box(Modifier.matchParentSize().pointerInput(index) {
                            detectTapGestures { returnTo(index) }
                        })
                    }
                }
            }
        } }
    }) { measurables, constraints ->
        var cardWidth = constraints.minWidth
        val cards = measurables.mapIndexed { index, measurable ->
            if (index > 0) cardWidth = minOf((cardWidth * 1.12f).roundToInt(), cardWidth + maxGrowth, constraints.maxWidth)
            measurable.measure(constraints.copy(minWidth = cardWidth, maxWidth = cardWidth, minHeight = 0))
        }
        var height = 0
        val offsets = cards.mapIndexed { index, card ->
            val previous = if (index == 0) 0 else geometry.getValue(visible[index - 1].key).top
            val opener = visible[index].trigger?.bounds?.top?.roundToInt() ?: inset
            val y = (previous + opener - inset).coerceIn(0, (constraints.maxHeight - card.height).coerceAtLeast(0))
            geometry.getValue(visible[index].key).top = y
            height = maxOf(height, y + card.height)
            y
        }
        val width = if (cards.size < 2) cardWidth else
            GlassSubmenuMotion.stackExtent(cards[cards.lastIndex - 1].width, cardWidth, phase() / .3f)
        cards.forEachIndexed { index, card -> geometry.getValue(visible[index].key).left = width - card.width }
        if (host != null) {
            val card = cards.lastOrNull()?.takeIf { cards.size > 1 }
            host.topBounds = card?.let { Rect((width - it.width).toFloat(), offsets.last().toFloat(),
                width.toFloat(), (offsets.last() + it.height).toFloat()) }
            val topBounds = host.topBounds
            val anchor = visible.lastOrNull()?.trigger?.bounds
            host.topOutline = if (topBounds == null || anchor == null) null else {
                val index = offsets.lastIndex - 1
                val origin = anchor.translate(Offset((width - cards[index].width).toFloat(), offsets[index].toFloat()))
                val outline: () -> RoundRect = { GlassSubmenuMotion.outline(origin, topBounds, phase(), density) }
                outline
            }
        }
        val displayedHeight = if (cards.size < 2) height else {
            val parentHeight = (0 until cards.lastIndex).maxOf { offsets[it] + cards[it].height }
            GlassSubmenuMotion.stackExtent(parentHeight, height, phase())
        }
        layout(width, displayedHeight.coerceAtLeast(constraints.minHeight)) {
            cards.forEachIndexed { index, card ->
                card.placeWithLayer(width - card.width, offsets[index]) {
                    alpha = if (index < cards.lastIndex && host?.expanded?.invoke() == false) 0f else 1f
                }
            }
        }
    }
}

@Composable
private fun BoxScope.GlassSubmenuPane(backdrop: Backdrop, dark: Boolean, size: IntSize, frame: (Rect) -> RoundRect,
    optics: () -> Float, opacity: () -> Float, shadow: () -> Float) {
    if (size.width <= 0 || size.height <= 0) return
    val bounds = Rect(Offset.Zero, Size(size.width.toFloat(), size.height.toFloat()))
    val outline = frame(bounds)
    val rect = outline.boundingRect
    val density = LocalDensity.current
    val translation = rect.center - bounds.center
    val radius = with(density) { outline.topLeftCornerRadius.x.toDp() }
    Box(Modifier.matchParentSize().requiredSize(with(density) { rect.width.coerceAtLeast(1f).toDp() },
        with(density) { rect.height.coerceAtLeast(1f).toDp() })
        .playerGlassSurface(backdrop, dark, shape = { RoundedCornerShape(radius) }, optics = optics,
            frost = { 6f }, opacity = opacity, shadowAlpha = shadow, layer = {
                translationX = translation.x
                translationY = translation.y
                alpha = opacity()
            }))
}
