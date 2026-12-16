package io.github.gaboron.amllspw.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val queueRowHeight = 52.dp
private const val queueMaxVisibleRows = 14
private val queueRowShape = RoundedCornerShape(10.dp)

@Composable
internal fun PlayerQueuePanel(
    queue: PlayerQueue?, busy: Boolean, error: String?, reducedMotion: Boolean, showActual: Boolean,
    onOrderChange: (Boolean) -> Unit,
    onPlay: (String) -> Unit, onRemove: ((String) -> Unit)?,
    onMove: (List<PlayerQueueEntry>, PlayerQueueMove) -> Unit, onClear: (List<PlayerQueueEntry>) -> Unit,
) {
    val dark = LocalPlayerGlassDark.current
    val ink = if (dark) Color(0xfff7f7fa) else Color(0xff202026)
    val secondary = ink.copy(alpha = .67f)
    val random = queue?.random == true
    val actual = random && showActual
    val orderMotion = updateTransition(showActual, label = "Playback queue order")
    val orderMoving = orderMotion.isRunning || orderMotion.currentState != orderMotion.targetState
    val entries = queue?.entries(actual).orEmpty()
    val hasTracks = entries.isNotEmpty()
    val current = entries.indexOfFirst { it.id == queue?.current }
    val originalList = rememberLazyListState()
    val shuffledList = rememberLazyListState()
    val list = if (actual) shuffledList else originalList
    var clearOrder by remember { mutableStateOf<List<PlayerQueueEntry>?>(null) }
    val confirming = clearOrder?.takeIf { it == queue?.original }
    var drag by remember { mutableStateOf<PlayerQueueDrag?>(null) }
    val latestOrderChange by rememberUpdatedState(onOrderChange)
    val locatePulse = remember(entries, current, list, reducedMotion, drag != null) { Animatable(0f) }
    var locateRequest by remember(locatePulse) { mutableIntStateOf(0) }

    LaunchedEffect(actual, queue != null) {
        if (entries.isNotEmpty()) list.requestScrollToItem(current.coerceAtLeast(0))
    }
    LaunchedEffect(locatePulse, locateRequest) {
        if (locateRequest == 0 || current < 0) return@LaunchedEffect
        if (reducedMotion) list.requestScrollToItem(current) else list.animateQueueLocate(current, locatePulse)
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        PlayerQueueHeader(queue?.original?.size, ink, reducedMotion, orderMotion.takeIf { random }, onOrderChange,
            onLocate = if (current >= 0) ({ locateRequest++ }) else null,
            onClear = if (hasTracks && onRemove != null) ({ clearOrder = queue?.original }) else null,
            canLocate = drag == null, canClear = !busy && drag == null)
        AnimatedVisibility(
            visible = confirming != null,
            enter = if (reducedMotion) EnterTransition.None else expandVertically(expandFrom = Alignment.Top) + fadeIn(tween(160)),
            exit = if (reducedMotion) ExitTransition.None else shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText("清空播放列表？", Modifier.weight(1f), style = TextStyle(ink, 13.sp))
                QueueLabelButton("取消", secondary, enabled = confirming != null) { clearOrder = null }
                QueueLabelButton("确认", ink, enabled = confirming != null && !busy) {
                    confirming?.let { expected ->
                        clearOrder = null
                        onClear(expected)
                    }
                }
            }
        }
        if (error != null) BasicText(error, Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = TextStyle(secondary, 13.sp))

        AnimatedContent(
            targetState = queue,
            contentKey = { it?.original?.isNotEmpty() },
            transitionSpec = { queueBodyTransition(reducedMotion) },
            label = "Queue contents",
        ) { body ->
            if (body == null || body.original.isEmpty()) {
                if (body != null || error == null) BasicText(if (body == null) "正在读取播放列表…" else "播放列表为空",
                    Modifier.padding(horizontal = 10.dp, vertical = 16.dp), style = TextStyle(secondary, 14.sp))
            } else {
                val height by animateDpAsState(queueRowHeight * body.original.size.coerceAtMost(queueMaxVisibleRows),
                    if (reducedMotion) snap() else tween(queueResizeMillis), label = "Queue list height")
                val swipe = if (body.random && hasTracks) Modifier.queueOrderSwipe(actual) { latestOrderChange(it) }
                    else Modifier
                Box(Modifier.fillMaxWidth().height(height).clipToBounds().then(swipe)) {
                    if (body.random && !reducedMotion) {
                        orderMotion.AnimatedContent(
                            modifier = Modifier.fillMaxSize(),
                            transitionSpec = { (EnterTransition.None togetherWith ExitTransition.None).using(null) },
                        ) { paneActual ->
                            QueueTrackList(body.entries(paneActual), body.current, if (paneActual) shuffledList else originalList,
                                ink, secondary, interactive = hasTracks && paneActual == actual, busy = busy, reorder = false,
                                reducedMotion = false, orderMoving = orderMoving, orderPhase = queueOrderPhase(),
                                orderDirection = if (paneActual) 1 else -1, drag = null, onDrag = {},
                                locatePulse = locatePulse.asState(), onPlay = onPlay, onRemove = onRemove, onMove = onMove)
                        }
                    } else {
                        QueueTrackList(body.entries(actual), body.current, list, ink, secondary, interactive = hasTracks,
                            busy = busy, reorder = onRemove != null && !body.random && body.original.size > 1, reducedMotion = reducedMotion,
                            orderMoving = false, orderPhase = null, orderDirection = 0, drag = drag, onDrag = { drag = it },
                            locatePulse = locatePulse.asState(), onPlay = onPlay, onRemove = onRemove, onMove = onMove)
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueTrackList(
    entries: List<PlayerQueueEntry>, current: String?, list: LazyListState, ink: Color, secondary: Color,
    interactive: Boolean, busy: Boolean, reorder: Boolean, reducedMotion: Boolean, orderMoving: Boolean,
    orderPhase: State<Float>?, orderDirection: Int, drag: PlayerQueueDrag?, onDrag: (PlayerQueueDrag?) -> Unit,
    locatePulse: State<Float>,
    onPlay: (String) -> Unit, onRemove: ((String) -> Unit)?, onMove: (List<PlayerQueueEntry>, PlayerQueueMove) -> Unit,
) {
    val canReorder = interactive && reorder && !busy
    val activeDrag = drag?.takeIf { canReorder && entries.getOrNull(it.from)?.id == it.entry.id }
    val latestMove by rememberUpdatedState(onMove)
    val latestDrag by rememberUpdatedState(activeDrag)
    var dropped by remember(entries, list, reducedMotion) { mutableStateOf<QueueReorderPreview?>(null) }
    var landing by remember(list) { mutableStateOf<QueueDragLanding?>(null) }
    val rise = remember(activeDrag?.entry?.id, reducedMotion) { Animatable(if (reducedMotion) 1f else 0f) }
    val settle = remember(landing) { Animatable(0f) }
    LaunchedEffect(rise) {
        if (activeDrag != null && !reducedMotion) rise.animateTo(1f, tween(145))
    }
    LaunchedEffect(landing) {
        if (landing != null) {
            settle.animateTo(1f, tween(200))
            landing = null
        }
    }
    val dragPreview by remember(list) { derivedStateOf { latestDrag?.preview(list.layoutInfo) } }
    val preview = (dragPreview ?: dropped)?.takeIf { it.from != it.to }
    var lastPreview by remember(list) { mutableStateOf<QueueReorderPreview?>(null) }
    SideEffect {
        if (preview != lastPreview) {
            // Keep the viewport at the same slot when a different key moves into its first row.
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
            lastPreview = preview
        }
    }
    LaunchedEffect(dropped, busy) {
        if (dropped != null && !busy) {
            // The host snapshot can arrive after its command returns.
            delay(180)
            dropped = null
        }
    }
    val density = LocalDensity.current
    val rowPx = with(density) { queueRowHeight.roundToPx().toFloat() }
    val scrollMotion = interactive && !reducedMotion && !orderMoving && activeDrag == null
    val momentum = rememberQueueScrollMomentum(list, scrollMotion, rowPx)
    val wheelAnchor = remember(list) { mutableStateOf<Float?>(null) }
    val scope = rememberCoroutineScope()
    val latestScrollMotion by rememberUpdatedState(scrollMotion)
    val overscroll = remember(list, rowPx) { PlayerQueueOverscroll(scope, rowPx * .85f) { latestScrollMotion } }
    fun scrollShift(index: Int): Float =
        queueScrollRowShift(list, index, rowPx, momentum.floatValue, wheelAnchor.value, overscroll.offset)
    LaunchedEffect(activeDrag != null, list, rowPx) {
        if (activeDrag != null) list.scrollQueueWhileDragging(rowPx) { latestDrag?.y }
    }

    val semantics = if (interactive) Modifier else Modifier.semantics { hideFromAccessibility() }
    // Keep the observer attached for the lifetime of the pointer gesture.
    val scrollInput = if (interactive && !reducedMotion) Modifier.queueScrollInput(wheelAnchor, list, overscroll)
        else Modifier
    LaunchedEffect(interactive, reducedMotion, orderMoving) {
        if (!interactive || reducedMotion || orderMoving) overscroll.reset()
    }
    val rowActions = interactive && !busy && activeDrag == null && dropped == null && landing == null
    val finishDrag by rememberUpdatedState<(PlayerQueueDrag, QueueReorderPreview, PlayerQueueMove?) -> Unit> { drawn, destination, move ->
        if (!reducedMotion) landing = QueueDragLanding(drawn.entry, drawn.visibleCenter(rise.value), rise.value)
        if (move != null) {
            dropped = destination
            latestMove(entries, move)
        }
    }
    val gestures = if (canReorder && dropped == null && landing == null) {
        Modifier.queueDrag(entries, list, ::scrollShift, onDrag) { drawn, destination, move ->
            finishDrag(drawn, destination, move)
        }
    } else Modifier
    val floating = activeDrag?.entry ?: landing?.entry?.takeIf { entry -> entries.any { it.id == entry.id } }
    Box(Modifier.fillMaxSize().then(semantics).then(scrollInput).nestedScroll(overscroll)) {
        LazyColumn(Modifier.fillMaxSize().padding(end = queueScrollbarGutter).then(gestures),
            state = list, userScrollEnabled = interactive, overscrollEffect = null) {
            items(entries.size, key = { entries[preview?.sourceIndex(it) ?: it].id }) { index ->
                val entry = entries[preview?.sourceIndex(index) ?: index]
                val placement = if (reducedMotion || orderMoving) Modifier
                    else Modifier.animateItem(fadeInSpec = tween(150), fadeOutSpec = tween(175))
                if (entry.id == floating?.id) {
                    Spacer(placement.fillMaxWidth().height(queueRowHeight))
                } else {
                    val slide = if (orderPhase == null) Modifier
                        else Modifier.queueOrderSlide(orderPhase, orderDirection, list, index)
                    val modifier = placement.then(slide).graphicsLayer { translationY = scrollShift(index) }
                    QueueRow(entry, index, current == entry.id, ink, secondary, modifier,
                        reorder = reorder, enabled = rowActions, reducedMotion = reducedMotion, locatePulse = locatePulse,
                        onPlay = { onPlay(entry.id) }, onRemove = onRemove?.let { remove -> { remove(entry.id) } },
                        moveUp = { queueMoveAt(entries, entry.id, index - 1)?.let { onMove(entries, it) } },
                        moveDown = { queueMoveAt(entries, entry.id, index + 2)?.let { onMove(entries, it) } },
                        canMoveUp = rowActions && canReorder && index > 0,
                        canMoveDown = rowActions && canReorder && index < entries.lastIndex)
                }
            }
        }
        if (interactive && (list.canScrollBackward || list.canScrollForward)) {
            val style = LocalScrollbarStyle.current
            VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                style = style.copy(unhoverColor = ink.copy(alpha = .44f), hoverColor = secondary,
                    hoverDurationMillis = if (reducedMotion) 0 else style.hoverDurationMillis))
        }
        if (floating != null) {
            val index = preview?.to ?: activeDrag?.from ?: entries.indexOfFirst { it.id == floating.id }
            val release = landing
            val elevation = { release?.let { it.elevation * (1f - settle.value) } ?: rise.value }
            val lifted = Modifier.padding(end = queueScrollbarGutter).graphicsLayer {
                val center = if (release == null) {
                    latestDrag?.visibleCenter(rise.value) ?: activeDrag?.visibleCenter(rise.value) ?: 0f
                } else {
                    val slotCenter = (index - list.firstVisibleItemIndex + .5f) * rowPx -
                        list.firstVisibleItemScrollOffset + scrollShift(index)
                    release.centerY + (slotCenter - release.centerY) * settle.value
                }
                translationY = center - rowPx / 2f
            }.semantics { hideFromAccessibility() }
            QueueFloatingRow(floating, index, current == floating.id, ink, secondary, lifted, elevation, reducedMotion, locatePulse)
        }
    }
}

@Composable
private fun QueueFloatingRow(entry: PlayerQueueEntry, index: Int, current: Boolean, ink: Color, secondary: Color,
    modifier: Modifier, elevation: () -> Float, reducedMotion: Boolean, locatePulse: State<Float>) {
    val backdrop = LocalPlayerGlassBackdrop.current
    val dark = LocalPlayerGlassDark.current
    Box(modifier) {
        if (backdrop != null) {
            Box(Modifier.matchParentSize().graphicsLayer { alpha = elevation() * .78f }
                .playerGlassSurface(backdrop, dark, shape = { queueRowShape }, optics = { 1f }, frost = { 6f },
                    opacity = { .62f }, shadowAlpha = { .22f }))
        }
        QueueRow(entry, index, current, ink, secondary, Modifier.drawBehind {
            val lift = elevation()
            val corner = CornerRadius(10.dp.toPx())
            drawRoundRect(ink.copy(alpha = lift * .13f), cornerRadius = corner)
            drawRoundRect(ink.copy(alpha = lift * .2f), cornerRadius = corner, style = Stroke(1.dp.toPx()))
        }, reorder = true, enabled = false, reducedMotion = reducedMotion, locatePulse = locatePulse,
            onPlay = {}, onRemove = {}, moveUp = {}, moveDown = {}, canMoveUp = false, canMoveDown = false)
    }
}

@Composable
private fun QueueLabelButton(label: String, ink: Color, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 44.dp).queueControl(ink, enabled)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center) {
        BasicText(label, style = TextStyle(ink.copy(alpha = if (enabled) ink.alpha else .38f), 13.sp))
    }
}

@Composable
private fun QueueRow(entry: PlayerQueueEntry, index: Int, current: Boolean,
    ink: Color, secondary: Color, modifier: Modifier, reorder: Boolean, enabled: Boolean,
    reducedMotion: Boolean, locatePulse: State<Float>,
    onPlay: () -> Unit, onRemove: (() -> Unit)?, moveUp: () -> Unit, moveDown: () -> Unit,
    canMoveUp: Boolean, canMoveDown: Boolean) {
    val playingFill by animateFloatAsState(if (current) .115f else 0f,
        if (reducedMotion) snap() else tween(180), label = "Playing row highlight")
    val fill = playingFill + if (current) locatePulse.value * .16f else 0f
    Row(modifier.fillMaxWidth().height(queueRowHeight).clip(queueRowShape).background(ink.copy(alpha = fill)),
        verticalAlignment = Alignment.CenterVertically) {
        val label = entry.title.ifBlank { "未知曲目" }
        Row(Modifier.weight(1f).fillMaxHeight().queueControl(ink, enabled)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "播放", onClick = onPlay)
            .semantics {
                if (current) stateDescription = "当前曲目"
                customActions = buildList {
                    if (canMoveUp) add(CustomAccessibilityAction("上移") { moveUp(); true })
                    if (canMoveDown) add(CustomAccessibilityAction("下移") { moveDown(); true })
                }
            }, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) {
                if (current) Canvas(Modifier.size(14.dp)) {
                    for ((column, height) in listOf(.45f, .85f, .6f).withIndex()) {
                        val x = size.width * (.18f + column * .31f)
                        drawLine(ink, Offset(x, size.height * (1f - height)), Offset(x, size.height * .93f),
                            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    }
                } else BasicText("${index + 1}", style = TextStyle(secondary, 12.sp), maxLines = 1)
            }
            Column(Modifier.weight(1f).padding(end = 4.dp)) {
                BasicText(label, style = TextStyle(ink, 14.sp, if (current) FontWeight.SemiBold else FontWeight.Medium),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (entry.artist.isNotBlank()) BasicText(entry.artist, style = TextStyle(secondary, 12.sp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onRemove != null) Box(Modifier.size(44.dp, queueRowHeight).queueControl(ink, enabled)
            .clickable(enabled = enabled, role = Role.Button, onClick = onRemove)
            .semantics { contentDescription = "移除 $label" }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(12.dp)) {
                drawLine(secondary, Offset.Zero, Offset(size.width, size.height), 1.4.dp.toPx(), StrokeCap.Round)
                drawLine(secondary, Offset(0f, size.height), Offset(size.width, 0f), 1.4.dp.toPx(), StrokeCap.Round)
            }
        }
        if (reorder) Box(Modifier.size(queueHandleWidth, queueRowHeight), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(16.dp)) {
                for (row in 1..3) {
                    val y = size.height * row / 4
                    drawLine(secondary, Offset(0f, y), Offset(size.width, y), 1.5.dp.toPx(), StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun Modifier.queueControl(ink: Color, enabled: Boolean): Modifier {
    val interactions = remember { MutableInteractionSource() }
    val hover by interactions.collectIsHoveredAsState()
    var focus by remember { mutableStateOf(false) }
    val alpha = when {
        enabled && focus -> .22f
        enabled && hover -> .15f
        else -> 0f
    }
    return clip(queueRowShape).background(ink.copy(alpha = alpha))
        .hoverable(interactions, enabled).onFocusChanged { focus = it.isFocused }
}
