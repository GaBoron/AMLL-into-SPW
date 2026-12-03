@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.ui.PlayerQueue
import io.github.gaboron.amllspw.ui.PlayerQueueEntry
import io.github.gaboron.amllspw.ui.PlayerQueueMove
import io.github.gaboron.amllspw.ui.PlayerQueuePanel
import io.github.gaboron.amllspw.ui.queueMoveAt
import io.github.gaboron.amllspw.ui.rememberQueueScrollLag
import org.jetbrains.skia.Bitmap

internal fun verifyPlayerQueue() {
    val original = List(10) { PlayerQueueEntry("entry-$it", "Same title", "Artist") }
    val queue = PlayerQueue(original, original.reversed(), current = null, random = true)
    check(queueMoveAt(original, original[1].id, 0) == PlayerQueueMove(original[1].id, original[0].id))
    check(queueMoveAt(original, original[0].id, original.size) == PlayerQueueMove(original[0].id, null))
    check(queueMoveAt(original, original[0].id, 1) == null)
    check(queueMoveAt(original, "removed", 0) == null)
    check(queue.copy(random = false).entries(actual = true) == original)

    val selections = mutableListOf<String>()
    val moves = mutableListOf<PlayerQueueMove>()
    val mounted = mutableStateOf(true)
    val displayed = mutableStateOf(queue)
    val rememberedActual = mutableStateOf(true)
    val scene = ImageComposeScene(width = 420, height = 480) {
        if (mounted.value) PlayerQueuePanel(displayed.value, busy = false, error = null, reducedMotion = true,
            showActual = rememberedActual.value, onOrderChange = { rememberedActual.value = it },
            onPlay = { selections += it }, onRemove = {},
            onMove = { expected, request ->
                check(expected == original)
                moves += request
            }, onClear = {})
    }
    try {
        var frame = 0L
        var eventTime = 0L
        fun draw() = scene.render(frame.also { frame += 16_666_667L }).close()
        fun pointer(event: PointerEventType, x: Float, y: Float, type: PointerType, down: Boolean = true) {
            eventTime += 75
            if (type == PointerType.Mouse) scene.sendPointerEvent(event, Offset(x, y), type = type,
                timeMillis = eventTime,
                buttons = PointerButtons(isPrimaryPressed = down),
                button = if (event == PointerEventType.Move) null else PointerButton.Primary)
            else scene.sendPointerEvent(event, Offset(x, y), type = type, timeMillis = eventTime)
            draw()
        }
        fun tap(x: Float, y: Float) {
            pointer(PointerEventType.Press, x, y, PointerType.Touch)
            pointer(PointerEventType.Release, x, y, PointerType.Touch, down = false)
        }
        fun drag(x: Float, start: Float, end: Float, type: PointerType, hold: Boolean = false) {
            pointer(PointerEventType.Press, x, start, type)
            if (hold) {
                // The scene runs the production long-press detector on its coroutine clock.
                Thread.sleep(570)
                draw()
            }
            pointer(PointerEventType.Move, x, (start + end) / 2, type)
            pointer(PointerEventType.Move, x, end, type)
            pointer(PointerEventType.Release, x, end, type, down = false)
        }

        repeat(3) { draw() }
        tap(96f, 123f)
        check(selections.lastOrNull() == original.last().id) { "The random view must play the host's first shuffled entry" }
        tap(94f, 67f)
        tap(96f, 123f)
        check(selections.lastOrNull() == original.first().id) { "Switching to original order must keep row actions aligned" }
        drag(382f, 123f, 207f, PointerType.Mouse)
        check(moves.isEmpty()) { "Random mode must not reorder the original list" }

        fun reopen() {
            mounted.value = false
            draw()
            mounted.value = true
            repeat(3) { draw() }
        }
        reopen()
        tap(96f, 123f)
        check(selections.size == 3 && selections.last() == original.first().id) {
            "Reopening the queue discarded the selected random view"
        }

        fun swipe(from: Float, to: Float) {
            pointer(PointerEventType.Press, from, 123f, PointerType.Touch)
            pointer(PointerEventType.Move, (from + to) / 2, 123f, PointerType.Touch)
            pointer(PointerEventType.Move, to, 123f, PointerType.Touch)
            pointer(PointerEventType.Release, to, 123f, PointerType.Touch, down = false)
        }
        swipe(280f, 120f)
        check(rememberedActual.value && selections.size == 3) { "Swiping left must switch to actual order" }
        swipe(120f, 280f)
        check(!rememberedActual.value && selections.size == 3) { "Swiping right must switch to original order" }

        displayed.value = queue.copy(random = false)
        draw()
        drag(382f, 69f, 153f, PointerType.Mouse)
        val expected = PlayerQueueMove(original[0].id, original[2].id)
        check(moves == listOf(expected)) { "Mouse drag issued the wrong queue move: $moves" }

        drag(92f, 214f, 64f, PointerType.Touch)
        check(moves.size == 1 && selections.size == 3) { "Touch scrolling started a move or played a row" }
        repeat(60) { draw() }
        tap(96f, 69f)
        check(selections.size == 4 && selections.last() != original.first().id) { "Touch swipe did not scroll the list: $selections" }

        reopen()
        drag(382f, 214f, 64f, PointerType.Touch)
        repeat(60) { draw() }
        tap(96f, 69f)
        check(moves.size == 1 && selections.size == 5 && selections.last() != original.first().id) {
            "A quick touch swipe starting on the handle must scroll without reordering"
        }

        reopen()
        drag(382f, 69f, 153f, PointerType.Stylus, hold = true)
        check(moves == listOf(expected, expected)) { "Pen hold and drag did not issue the same queue move: $moves" }
        drag(382f, 69f, 153f, PointerType.Touch, hold = true)
        check(moves == listOf(expected, expected, expected)) { "Touch hold and drag did not reorder the queue: $moves" }
    } finally {
        scene.close()
    }
    verifyQueueOrderMotion()
    verifyQueueScrollLag()
    println("Player queue: remembered random view, horizontal stagger, bounded scroll lag and pointer gestures passed")
}

private fun verifyQueueScrollLag() {
    val list = LazyListState()
    val scrolling = mutableStateOf(false)
    lateinit var lag: FloatState
    val scene = ImageComposeScene(width = 240, height = 312) {
        lag = rememberQueueScrollLag(list, enabled = true, rowHeight = 52f, limit = 6f)
        LazyColumn(state = list) { items(24) { Spacer(Modifier.height(52.dp)) } }
        LaunchedEffect(scrolling.value) {
            if (scrolling.value) list.scroll {
                repeat(12) {
                    withFrameNanos { }
                    scrollBy(15f)
                }
            }
        }
    }
    try {
        var frame = 0L
        fun draw() = scene.render(frame.also { frame += 16_666_667L }).close()
        draw()
        scrolling.value = true
        val peak = List(17) {
            draw()
            lag.floatValue
        }.max()
        check(list.firstVisibleItemIndex > 0 && peak in 1f..6f) { "Vertical scroll lag was missing or too large: $peak" }
        repeat(24) { draw() }
        check(lag.floatValue == 0f) { "Rows did not settle after scrolling" }
    } finally {
        scene.close()
    }
}

private fun verifyQueueOrderMotion() {
    val original = List(10) { PlayerQueueEntry("track-$it", "MMMM", "") }
    val random = PlayerQueue(original, original.reversed(), current = null, random = true)
    val actual = mutableStateOf(false)
    val scene = ImageComposeScene(width = 420, height = 480) {
        PlayerQueuePanel(random, busy = false, error = null, reducedMotion = false, showActual = actual.value,
            onOrderChange = {}, onPlay = {}, onRemove = {}, onMove = { _, _ -> }, onClear = {})
    }
    try {
        fun render(ms: Long) = scene.render(ms * 1_000_000)
        fun Bitmap.titleStart(row: Int, left: Int): Int? {
            val center = 124 + row * 52
            return (left until 407).firstOrNull { x ->
                (center - 10..center + 10).any { y ->
                    val color = getColor(x, y)
                    (color ushr 24) > 180 && ((color ushr 16) and 255) > 210
                }
            }
        }
        render(0).close()
        render(16).close()
        actual.value = true
        render(32).close()
        render(48).close()
        render(166).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val top = checkNotNull(pixels.titleStart(row = 0, left = 100)) { "The incoming top row did not slide in" }
                val lower = checkNotNull(pixels.titleStart(row = 4, left = 100)) { "The incoming lower row did not slide in" }
                check(lower > top + 35) { "Rows did not have distinct horizontal offsets: $top, $lower" }
            }
        }
        render(450).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val top = pixels.titleStart(row = 0, left = 40)
                val lower = pixels.titleStart(row = 4, left = 40)
                check(top != null && top == lower && top < 65) { "The rows did not settle to the same left edge" }
            }
        }
    } finally {
        scene.close()
    }
}
