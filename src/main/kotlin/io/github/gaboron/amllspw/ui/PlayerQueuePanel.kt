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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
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

private val queueRowHeight = 52.dp
private const val queueMaxVisibleRows = 14
private val queueRowShape = RoundedCornerShape(10.dp)

@Composable
internal fun PlayerQueuePanel(
    queue: PlayerQueue?, busy: Boolean, error: String?, reducedMotion: Boolean, showActual: Boolean,
    onOrderChange: (Boolean) -> Unit,
    onPlay: (String) -> Unit, onRemove: (String) -> Unit,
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
            onClear = if (hasTracks) ({ clearOrder = queue?.original }) else null,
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
                            busy = busy, reorder = !body.random && body.original.size > 1, reducedMotion = reducedMotion,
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
    onPlay: (String) -> Unit, onRemove: (String) -> Unit, onMove: (List<PlayerQueueEntry>, PlayerQueueMove) -> Unit,
) {
    val canReorder = interactive && reorder && !busy
    val activeDrag = drag?.takeIf { canReorder }
    val latestMove by rememberUpdatedState(onMove)
    val latestDrag by rememberUpdatedState(activeDrag)
    val density = LocalDensity.current
    val edge = with(density) { queueHandleWidth.toPx() }
    val rowPx = with(density) { queueRowHeight.roundToPx().toFloat() }
    val scrollMotion = interactive && !reducedMotion && !orderMoving && activeDrag == null
    val momentum = rememberQueueScrollMomentum(list, scrollMotion, rowPx)
    val wheelAnchor = remember(list) { mutableStateOf<Float?>(null) }
    val insertion by remember(entries, list) {
        derivedStateOf {
            val position = latestDrag ?: return@derivedStateOf null
            val layout = list.layoutInfo
            val slot = layout.queueSlot(position.y) ?: return@derivedStateOf null
            if (queueMoveAt(entries, position.id, slot) == null) return@derivedStateOf null
            val rows = layout.visibleItemsInfo
            (rows.firstOrNull { it.index == slot }?.offset ?: rows.last().let { it.offset + it.size })
                .coerceIn(layout.viewportStartOffset + 1, (layout.viewportEndOffset - 1).coerceAtLeast(layout.viewportStartOffset + 1))
        }
    }
    LaunchedEffect(activeDrag != null, list, edge) {
        if (activeDrag != null) list.scrollQueueWhileDragging(edge) { latestDrag?.y }
    }

    val semantics = if (interactive) Modifier else Modifier.semantics { hideFromAccessibility() }
    val wheelInput = if (scrollMotion) Modifier.queueWheelAnchor(wheelAnchor) else Modifier
    Box(Modifier.fillMaxSize().then(semantics).then(wheelInput)) {
        val gestures = if (canReorder) Modifier.queueDrag(entries, list, onDrag, { latestMove(entries, it) })
            else Modifier
        LazyColumn(Modifier.fillMaxSize().padding(end = queueScrollbarGutter).then(gestures),
            state = list, userScrollEnabled = interactive) {
            itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                val placement = if (reducedMotion || orderMoving) Modifier
                    else Modifier.animateItem(fadeInSpec = tween(150), fadeOutSpec = tween(175))
                val slide = if (orderPhase == null) Modifier else Modifier.queueOrderSlide(orderPhase, orderDirection, list, index)
                val modifier = placement.then(slide).queueScrollSpacing(list, index, momentum, rowPx, wheelAnchor)
                QueueRow(entry, index, current == entry.id, activeDrag?.id == entry.id, ink, secondary,
                    modifier, reorder = reorder, enabled = interactive && !busy && activeDrag == null,
                    reducedMotion = reducedMotion, locatePulse = locatePulse,
                    onPlay = { onPlay(entry.id) }, onRemove = { onRemove(entry.id) },
                    moveUp = { queueMoveAt(entries, entry.id, index - 1)?.let { onMove(entries, it) } },
                    moveDown = { queueMoveAt(entries, entry.id, index + 2)?.let { onMove(entries, it) } },
                    canMoveUp = canReorder && index > 0, canMoveDown = canReorder && index < entries.lastIndex)
            }
        }
        if (interactive && (list.canScrollBackward || list.canScrollForward)) {
            val style = LocalScrollbarStyle.current
            VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                style = style.copy(unhoverColor = ink.copy(alpha = .44f), hoverColor = secondary,
                    hoverDurationMillis = if (reducedMotion) 0 else style.hoverDurationMillis))
        }
        if (activeDrag != null) Canvas(Modifier.matchParentSize()) {
            insertion?.toFloat()?.let { y ->
                drawLine(ink, Offset(6.dp.toPx(), y), Offset(size.width - 12.dp.toPx(), y),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
        }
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
private fun QueueRow(entry: PlayerQueueEntry, index: Int, current: Boolean, dragging: Boolean,
    ink: Color, secondary: Color, modifier: Modifier, reorder: Boolean, enabled: Boolean,
    reducedMotion: Boolean, locatePulse: State<Float>,
    onPlay: () -> Unit, onRemove: () -> Unit, moveUp: () -> Unit, moveDown: () -> Unit,
    canMoveUp: Boolean, canMoveDown: Boolean) {
    val playingFill by animateFloatAsState(if (current) .115f else 0f,
        if (reducedMotion) snap() else tween(180), label = "Playing row highlight")
    val fill = if (dragging) .19f else playingFill + if (current) locatePulse.value * .16f else 0f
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
        Box(Modifier.size(44.dp, queueRowHeight).queueControl(ink, enabled)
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
