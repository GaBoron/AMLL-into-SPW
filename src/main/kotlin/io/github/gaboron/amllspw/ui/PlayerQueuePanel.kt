package io.github.gaboron.amllspw.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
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
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val queueRowHeight = 52.dp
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
    val orderMotion = if (random) updateTransition(showActual, label = "Playback queue order") else null
    val orderMoving = orderMotion?.let { it.isRunning || it.currentState != it.targetState } == true
    val entries = queue?.entries(actual).orEmpty()
    val current = entries.indexOfFirst { it.id == queue?.current }
    val originalList = rememberLazyListState()
    val shuffledList = rememberLazyListState()
    val list = if (actual) shuffledList else originalList
    val scope = rememberCoroutineScope()
    var clearOrder by remember { mutableStateOf<List<PlayerQueueEntry>?>(null) }
    val confirming = clearOrder?.takeIf { it == queue?.original }
    var drag by remember { mutableStateOf<PlayerQueueDrag?>(null) }
    val latestOrderChange by rememberUpdatedState(onOrderChange)

    LaunchedEffect(actual, queue != null) {
        if (entries.isNotEmpty()) list.requestScrollToItem(current.coerceAtLeast(0))
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                BasicText("播放列表", style = TextStyle(ink, 18.sp, FontWeight.SemiBold), maxLines = 1)
                if (queue != null) BasicText("${queue.original.size} 首", Modifier.padding(start = 9.dp),
                    style = TextStyle(secondary, 13.sp), maxLines = 1)
            }
            if (current >= 0) QueueLabelButton("定位", ink, enabled = drag == null) { scope.launch { list.scrollToItem(current) } }
            if (entries.isNotEmpty()) QueueLabelButton("清空", secondary, enabled = !busy && drag == null) {
                clearOrder = queue?.original
            }
        }
        if (confirming != null) {
            Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText("清空播放列表？", Modifier.weight(1f), style = TextStyle(ink, 13.sp))
                QueueLabelButton("取消", secondary) { clearOrder = null }
                QueueLabelButton("确认", ink) {
                    clearOrder = null
                    onClear(confirming)
                }
            }
        }
        if (orderMotion != null) QueueOrderSwitch(orderMotion, reducedMotion, ink, onOrderChange)
        if (error != null) BasicText(error, Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = TextStyle(secondary, 13.sp))

        if (queue == null || queue.original.isEmpty()) {
            if (queue != null || error == null) BasicText(if (queue == null) "正在读取播放列表…" else "播放列表为空",
                Modifier.padding(horizontal = 10.dp, vertical = 16.dp), style = TextStyle(secondary, 14.sp))
        } else {
            val swipe = if (random) Modifier.queueOrderSwipe(actual) { latestOrderChange(it) } else Modifier
            Box(Modifier.fillMaxWidth().height(queueRowHeight * queue.original.size.coerceAtMost(9))
                .clipToBounds().then(swipe)) {
                if (orderMotion != null && !reducedMotion) {
                    orderMotion.AnimatedContent(
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = { (EnterTransition.None togetherWith ExitTransition.None).using(null) },
                    ) { paneActual ->
                        QueueTrackList(queue.entries(paneActual), queue.current, if (paneActual) shuffledList else originalList,
                            ink, secondary, interactive = paneActual == actual, busy = busy, reorder = false,
                            reducedMotion = false, orderMoving = orderMoving, orderPhase = queueOrderPhase(),
                            orderDirection = if (paneActual) 1 else -1, drag = null, onDrag = {},
                            onPlay = onPlay, onRemove = onRemove, onMove = onMove)
                    }
                } else {
                    QueueTrackList(entries, queue.current, list, ink, secondary, interactive = true,
                        busy = busy, reorder = !random && entries.size > 1, reducedMotion = reducedMotion,
                        orderMoving = false, orderPhase = null, orderDirection = 0, drag = drag, onDrag = { drag = it },
                        onPlay = onPlay, onRemove = onRemove, onMove = onMove)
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
    onPlay: (String) -> Unit, onRemove: (String) -> Unit, onMove: (List<PlayerQueueEntry>, PlayerQueueMove) -> Unit,
) {
    val canReorder = reorder && !busy
    val activeDrag = drag?.takeIf { canReorder }
    val latestMove by rememberUpdatedState(onMove)
    val latestDrag by rememberUpdatedState(activeDrag)
    val density = LocalDensity.current
    val edge = with(density) { queueHandleWidth.toPx() }
    val rowPx = with(density) { queueRowHeight.roundToPx().toFloat() }
    val scrollLag = rememberQueueScrollLag(list, interactive && !reducedMotion && !orderMoving && activeDrag == null,
        rowPx, with(density) { 6.dp.toPx() })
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
    Box(Modifier.fillMaxSize().then(semantics)) {
        val gestures = if (canReorder) Modifier.queueDrag(entries, list, onDrag, { latestMove(entries, it) })
            else Modifier
        LazyColumn(Modifier.fillMaxSize().padding(end = queueScrollbarGutter).then(gestures),
            state = list, userScrollEnabled = interactive) {
            itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                val modifier = when {
                    orderPhase != null -> Modifier.queueOrderSlide(orderPhase, orderDirection, list, index)
                    !reducedMotion -> Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                    else -> Modifier
                }.queueScrollLag(list, index, scrollLag, rowPx)
                QueueRow(entry, index, current == entry.id, activeDrag?.id == entry.id, ink, secondary,
                    modifier, reorder = reorder, enabled = interactive && !busy && activeDrag == null,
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
private fun QueueOrderSwitch(motion: Transition<Boolean>, reducedMotion: Boolean, ink: Color, onChange: (Boolean) -> Unit) {
    val position by motion.animateFloat(
        transitionSpec = { if (reducedMotion) snap() else tween(queueOrderMotionMillis, easing = FastOutSlowInEasing) },
        label = "Selected queue order",
    ) { if (it) 1f else 0f }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp).padding(bottom = 6.dp)
        .clip(queueRowShape).background(ink.copy(alpha = .065f)).padding(3.dp)) {
        val half = maxWidth / 2
        Box(Modifier.matchParentSize()) {
            Box(Modifier.fillMaxHeight().width(half).offset { IntOffset((half.toPx() * position).roundToInt(), 0) }
                .background(ink.copy(alpha = .12f), queueRowShape))
        }
        Row(Modifier.fillMaxWidth()) {
            QueueOrderTab("原始顺序", !motion.targetState, ink, Modifier.weight(1f)) { if (motion.targetState) onChange(false) }
            QueueOrderTab("实际顺序", motion.targetState, ink, Modifier.weight(1f)) { if (!motion.targetState) onChange(true) }
        }
    }
}

@Composable
private fun QueueOrderTab(label: String, selected: Boolean, ink: Color, modifier: Modifier,
    onClick: () -> Unit) {
    Box(modifier.heightIn(min = 42.dp).queueControl(ink, enabled = true)
        .selectable(selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center) {
        BasicText(label, style = TextStyle(ink.copy(alpha = if (selected) 1f else .7f), 13.sp,
            if (selected) FontWeight.SemiBold else FontWeight.Medium))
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
    onPlay: () -> Unit, onRemove: () -> Unit, moveUp: () -> Unit, moveDown: () -> Unit,
    canMoveUp: Boolean, canMoveDown: Boolean) {
    val fill = if (dragging) .19f else if (current) .115f else 0f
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
