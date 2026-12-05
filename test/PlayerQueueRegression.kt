@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.gaboron.amllspw.ui.LocalPlayerGlassBackdrop
import io.github.gaboron.amllspw.ui.PlayerQueue
import io.github.gaboron.amllspw.ui.PlayerQueueEntry
import io.github.gaboron.amllspw.ui.PlayerQueueMove
import io.github.gaboron.amllspw.ui.PlayerQueueOverscroll
import io.github.gaboron.amllspw.ui.PlayerQueuePanel
import io.github.gaboron.amllspw.ui.playerGlassBackdrop
import io.github.gaboron.amllspw.ui.queueDragScrollSpeed
import io.github.gaboron.amllspw.ui.queueMoveAt
import io.github.gaboron.amllspw.ui.queueScrollInput
import io.github.gaboron.amllspw.ui.queueWheelAnchorShift
import io.github.gaboron.amllspw.ui.rememberQueueScrollMomentum
import io.github.gaboron.amllspw.ui.scrollEdgeOffset
import org.jetbrains.skia.Bitmap
import kotlin.math.abs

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
    val reducedMotion = mutableStateOf(true)
    val rememberedActual = mutableStateOf(true)
    var cleared: List<PlayerQueueEntry>? = null
    val scene = ImageComposeScene(width = 420, height = 480) {
        if (mounted.value) PlayerQueuePanel(displayed.value, busy = false, error = null, reducedMotion = reducedMotion.value,
            showActual = rememberedActual.value, onOrderChange = { rememberedActual.value = it },
            onPlay = { selections += it }, onRemove = {},
            onMove = { expected, request ->
                check(expected == original)
                moves += request
            }, onClear = { cleared = it })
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
        tap(96f, 72f)
        check(selections.lastOrNull() == original.last().id) { "The random view must play the host's first shuffled entry" }
        tap(266f, 23f)
        tap(96f, 72f)
        check(selections.lastOrNull() == original.first().id) { "Switching to original order must keep row actions aligned" }
        drag(382f, 72f, 156f, PointerType.Mouse)
        check(moves.isEmpty()) { "Random mode must not reorder the original list" }

        fun reopen() {
            mounted.value = false
            draw()
            mounted.value = true
            repeat(3) { draw() }
        }
        reopen()
        tap(96f, 72f)
        check(selections.size == 3 && selections.last() == original.first().id) {
            "Reopening the queue discarded the selected random view"
        }

        fun swipe(from: Float, to: Float) {
            pointer(PointerEventType.Press, from, 72f, PointerType.Touch)
            pointer(PointerEventType.Move, (from + to) / 2, 72f, PointerType.Touch)
            pointer(PointerEventType.Move, to, 72f, PointerType.Touch)
            pointer(PointerEventType.Release, to, 72f, PointerType.Touch, down = false)
        }
        swipe(280f, 120f)
        check(rememberedActual.value && selections.size == 3) { "Swiping left must switch to actual order" }
        swipe(120f, 280f)
        check(!rememberedActual.value && selections.size == 3) { "Swiping right must switch to original order" }

        displayed.value = queue.copy(random = false)
        reducedMotion.value = false
        draw()
        drag(382f, 69f, 153f, PointerType.Mouse)
        val expected = PlayerQueueMove(original[0].id, original[2].id)
        check(moves == listOf(expected)) { "Mouse drag issued the wrong queue move: $moves" }
        reducedMotion.value = true
        draw()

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
        reopen()
        drag(382f, 69f, 153f, PointerType.Touch, hold = true)
        check(moves == listOf(expected, expected, expected)) { "Touch hold and drag did not reorder the queue: $moves" }
        tap(390f, 23f)
        check(cleared == null) { "The clear icon bypassed confirmation" }
        tap(390f, 68f)
        check(cleared == original) { "The clear icon did not open the queue confirmation" }
    } finally {
        scene.close()
    }
    verifyQueueOrderMotion()
    verifyQueueScrollSpacing()
    verifyQueueActionMotion()
    verifyQueueDragPreview()
    verifyQueueOverscroll()
    println("Player queue: remembered order, 14-row height, scroll motion, action transitions and live drag preview passed")
}

private fun verifyQueueDragPreview() {
    val nearEdge = queueDragScrollSpeed(370f, 0, 434, 52f)
    val atEdge = queueDragScrollSpeed(434f, 0, 434, 52f)
    val pastEdge = queueDragScrollSpeed(468f, 0, 434, 52f)
    check(nearEdge > 0f && atEdge > nearEdge * 4f && pastEdge > atEdge * 1.5f)
    check(queueDragScrollSpeed(217f, 0, 434, 52f) == 0f && queueDragScrollSpeed(-34f, 0, 434, 52f) == -pastEdge)

    val original = List(24) { index ->
        val title = when (index) {
            0 -> "WWWWWWWWWWWW"
            1 -> "MMMMMMMM"
            else -> "Track ${index + 1}"
        }
        PlayerQueueEntry("track-$index", title, "")
    }
    val queue = mutableStateOf(PlayerQueue(original, original, null, random = false))
    val busy = mutableStateOf(false)
    val useBackdrop = mutableStateOf(false)
    val moves = mutableListOf<PlayerQueueMove>()
    val scene = ImageComposeScene(width = 420, height = 480) {
        val backdrop = rememberLayerBackdrop()
        Box {
            if (useBackdrop.value) {
                Box(Modifier.matchParentSize().playerGlassBackdrop(backdrop).background(Color(0xff335677)))
            }
            CompositionLocalProvider(LocalPlayerGlassBackdrop provides backdrop.takeIf { useBackdrop.value }) {
                PlayerQueuePanel(queue.value, busy.value, error = null, reducedMotion = false, showActual = false,
                    onOrderChange = {}, onPlay = {}, onRemove = {}, onClear = {}, onMove = { expected, move ->
                        check(expected == queue.value.original) { "Dropping submitted the visual preview as the host snapshot" }
                        moves += move
                        busy.value = true
                    })
            }
        }
    }
    try {
        var frame = 0L
        var eventTime = 0L
        fun render() = scene.render(frame.also { frame += 16_666_667L })
        fun draw(n: Int) = repeat(n) { render().close() }
        fun mouse(event: PointerEventType, y: Float) {
            eventTime += 20
            scene.sendPointerEvent(event, Offset(382f, y), type = PointerType.Mouse, timeMillis = eventTime,
                buttons = PointerButtons(isPrimaryPressed = event != PointerEventType.Release),
                button = if (event == PointerEventType.Move) null else PointerButton.Primary)
            draw(1)
        }
        fun titleVisible(xs: IntRange, center: Int): Boolean = render().use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                xs.any { x -> (center - 9..center + 9).any { y ->
                    val color = pixels.getColor(x, y)
                    (color ushr 24) > 180 && ((color ushr 16) and 255) > 200
                } }
            }
        }
        fun surfaceColor(y: Int) = render().use { image ->
            Bitmap.makeFromImage(image).use { pixels -> pixels.getColor(290, y) }
        }
        fun surfaceAlpha(y: Int) = surfaceColor(y) ushr 24

        draw(4)
        check(titleVisible(176..197, 72)) { "The dragged title fixture must be visible before pickup" }
        mouse(PointerEventType.Press, 69f)
        mouse(PointerEventType.Move, 190f)
        check(titleVisible(176..197, 72) && surfaceAlpha(72) < 15) {
            "Pickup immediately jumped or applied a solid material"
        }
        draw(24)
        check(titleVisible(176..197, 193) && !titleVisible(176..197, 72) && titleVisible(115..141, 72)) {
            "The grabbed song did not follow the mouse while its neighbor filled the vacated position"
        }
        check(surfaceAlpha(193) in 24..44) { "The floating song did not settle into a translucent, themed material" }
        check(moves.isEmpty()) { "Previewing a new order sent a playback command before release" }
        mouse(PointerEventType.Move, 69f)
        draw(24)
        mouse(PointerEventType.Release, 69f)
        check(moves.isEmpty() && titleVisible(176..197, 72)) { "Returning the song to its starting slot reordered it" }
        draw(18)

        mouse(PointerEventType.Press, 69f)
        mouse(PointerEventType.Move, 194f)
        draw(14)
        mouse(PointerEventType.Release, 194f)
        check(moves == listOf(PlayerQueueMove(original[0].id, original[3].id))) { "The preview and drop target diverged: $moves" }
        check(titleVisible(176..197, 197) && surfaceAlpha(197) > 20) {
            "Release lost the floating position or material on the first frame"
        }
        draw(18)
        check(titleVisible(176..197, 176) && surfaceAlpha(176) == 0) {
            "The lifted song did not settle into its slot and fade back to the row material"
        }
        val reordered = listOf(original[1], original[2], original[0]) + original.drop(3)
        queue.value = PlayerQueue(reordered, reordered, null, random = false)
        busy.value = false
        useBackdrop.value = true
        draw(8)

        mouse(PointerEventType.Press, 173f)
        mouse(PointerEventType.Move, 226f)
        draw(12)
        val glass = surfaceColor(229)
        check((glass and 255) - ((glass ushr 16) and 255) > 18) {
            "The floating surface lost the color of the shared glass backdrop"
        }
        mouse(PointerEventType.Move, 479f)
        draw(130)
        mouse(PointerEventType.Release, 479f)
        check(moves.lastOrNull() == PlayerQueueMove(original[0].id, null) && moves.size == 2) {
            "Dragging at the viewport edge did not scroll and place the same song at the tail: $moves"
        }
    } finally {
        scene.close()
    }
}

private fun verifyQueueScrollSpacing() {
    val viewport = 416f
    val height = 52f
    fun offset(y: Float, direction: Float) = scrollEdgeOffset(y, viewport, height, direction)
    fun gap(y: Float, direction: Float) = height + offset(y + height, direction) - offset(y, direction)
    check(gap(10f, 1f) in 34f..44f && gap(350f, 1f) > 64f) { "Scrolling down did not compress the exit and open the entrance" }
    check(gap(10f, -1f) > 64f && gap(350f, -1f) in 34f..44f) { "Reversing the scroll did not swap the two edges" }
    check(offset(120f, 0f) == 0f && offset(402f, 1f) > 0f && offset(290f, 1f) < 0f) {
        "Entering rows must trail, catch up, then move toward the exit"
    }
    fun anchorShift(y: Float, direction: Float) = queueWheelAnchorShift(y, 14f, viewport, height, direction)
    for (direction in listOf(-1f, 1f)) {
        check(anchorShift(120f, direction) == offset(116f, direction)) {
            "The row under the wheel moved away from its normal scroll position"
        }
        check(abs(anchorShift(141.99f, direction) - anchorShift(142.01f, direction)) < .03f) {
            "The wheel anchor jumped across a row boundary"
        }
    }
    val list = LazyListState()
    val scrolling = mutableStateOf(false)
    val anchor = mutableStateOf<Float?>(null)
    lateinit var momentum: FloatState
    val scene = ImageComposeScene(width = 240, height = 312) {
        momentum = rememberQueueScrollMomentum(list, enabled = true, rowHeight = height)
        val scope = rememberCoroutineScope()
        val overscroll = remember { PlayerQueueOverscroll(scope, 44f) { true } }
        Box(Modifier.fillMaxSize().queueScrollInput(anchor, list, overscroll).nestedScroll(overscroll)) {
            LazyColumn(Modifier.fillMaxSize(), state = list) { items(24) { Spacer(Modifier.height(height.dp)) } }
        }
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
            momentum.floatValue
        }.max()
        check(list.firstVisibleItemIndex > 0 && peak in .3f..1f) { "Vertical scroll did not drive the spacing: $peak" }
        repeat(32) { draw() }
        check(momentum.floatValue == 0f) { "Rows did not settle after scrolling" }

        val beforeWheel = list.firstVisibleItemIndex * height + list.firstVisibleItemScrollOffset
        scene.sendPointerEvent(PointerEventType.Scroll, Offset(105f, 95f), type = PointerType.Mouse,
            scrollDelta = Offset(0f, 1f))
        val wheelPeak = List(16) {
            draw()
            abs(momentum.floatValue)
        }.max()
        val afterWheel = list.firstVisibleItemIndex * height + list.firstVisibleItemScrollOffset
        check(afterWheel > beforeWheel && wheelPeak > .05f && anchor.value == 95f) {
            "Wheel input did not drive anchored spacing: $beforeWheel to $afterWheel, peak $wheelPeak, anchor ${anchor.value}"
        }
        scene.sendPointerEvent(PointerEventType.Move, Offset(105f, 174f), type = PointerType.Mouse)
        draw()
        check(anchor.value == 95f) { "Moving the mouse during settling shifted the wheel anchor" }
        scene.sendPointerEvent(PointerEventType.Press, Offset(105f, 174f), type = PointerType.Touch)
        draw()
        check(anchor.value == null) { "Touch scrolling inherited the mouse wheel anchor" }
        scene.sendPointerEvent(PointerEventType.Release, Offset(105f, 174f), type = PointerType.Touch)
    } finally {
        scene.close()
    }
}

private fun verifyQueueOverscroll() {
    val list = LazyListState()
    val anchor = mutableStateOf<Float?>(null)
    lateinit var overscroll: PlayerQueueOverscroll
    val scene = ImageComposeScene(width = 240, height = 312) {
        val scope = rememberCoroutineScope()
        overscroll = remember { PlayerQueueOverscroll(scope, 44f) { true } }
        Box(Modifier.fillMaxSize().queueScrollInput(anchor, list, overscroll).nestedScroll(overscroll)) {
            LazyColumn(Modifier.fillMaxSize(), state = list, overscrollEffect = null) {
                items(24) { Spacer(Modifier.height(52.dp)) }
            }
        }
    }
    try {
        var frame = 0L
        var eventTime = 0L
        fun draw(n: Int = 1) = repeat(n) { scene.render(frame.also { frame += 16_666_667L }).close() }
        fun wheel(delta: Float) {
            scene.sendPointerEvent(PointerEventType.Scroll, Offset(100f, 140f), type = PointerType.Mouse,
                timeMillis = eventTime, scrollDelta = Offset(0f, delta))
            eventTime += 16
            draw()
        }
        fun touch(event: PointerEventType, y: Float) {
            eventTime += 55
            scene.sendPointerEvent(event, Offset(100f, y), type = PointerType.Touch, timeMillis = eventTime)
            draw()
        }

        draw(3)
        wheel(-1f)
        val firstWheel = overscroll.offset
        wheel(-1f)
        val secondWheel = overscroll.offset
        check(firstWheel > 10f && secondWheel > firstWheel && secondWheel - firstWheel < firstWheel) {
            "Equal wheel steps did not encounter rising resistance at the top: $firstWheel, $secondWheel"
        }
        Thread.sleep(150)
        draw(75)
        check(overscroll.offset == 0f && !list.canScrollBackward) { "The wheel stretch did not return to the top" }

        list.requestScrollToItem(23)
        draw(3)
        check(!list.canScrollForward)
        wheel(1f)
        check(abs(overscroll.offset + firstWheel) < .1f) { "Bottom wheel resistance did not mirror the top edge" }
        overscroll.reset()
        touch(PointerEventType.Press, 229f)
        touch(PointerEventType.Move, 169f)
        val firstTouch = -overscroll.offset
        touch(PointerEventType.Move, 109f)
        val secondTouch = -overscroll.offset
        check(firstTouch > 12f && secondTouch > firstTouch && secondTouch - firstTouch < firstTouch && secondTouch < 44f) {
            "Dragging farther beyond the bottom did not add progressively less motion: $firstTouch, $secondTouch"
        }
        touch(PointerEventType.Release, 109f)
        val released = -overscroll.offset
        draw(10)
        check(-overscroll.offset in .1f..<released) { "The touch stretch did not animate back on release" }
        draw(65)
        check(overscroll.offset == 0f && !list.canScrollForward) { "The touch stretch changed the resting scroll position" }
    } finally {
        scene.close()
    }
}

private fun verifyQueueOrderMotion() {
    val original = List(16) { PlayerQueueEntry("track-$it", "MMMM", "") }
    val random = PlayerQueue(original, original.reversed(), current = null, random = true)
    val actual = mutableStateOf(false)
    val scene = ImageComposeScene(width = 420, height = 830) {
        PlayerQueuePanel(random, busy = false, error = null, reducedMotion = false, showActual = actual.value,
            onOrderChange = {}, onPlay = {}, onRemove = {}, onMove = { _, _ -> }, onClear = {})
    }
    try {
        fun render(ms: Long) = scene.render(ms * 1_000_000)
        fun Bitmap.titleStart(row: Int, left: Int): Int? {
            val center = 72 + row * 52
            return (left until 407).firstOrNull { x ->
                (center - 10..center + 10).any { y ->
                    val color = getColor(x, y)
                    (color ushr 24) > 180 && ((color ushr 16) and 255) > 210
                }
            }
        }
        fun Bitmap.thumbStart() = (233 until 363).firstOrNull { x -> (getColor(x, 13) ushr 24) >= 43 }
        fun Bitmap.labelPeak(left: Int) = (left until left + 55).maxOf { x ->
            (16..29).maxOf { y -> getColor(x, y) ushr 24 }
        }
        render(0).close()
        render(16).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val thumb = pixels.thumbStart()
                check(thumb != null && thumb in 233..245 && pixels.labelPeak(237) > pixels.labelPeak(304))
            }
        }
        actual.value = true
        render(32).close()
        render(48).close()
        render(70).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val thumb = pixels.thumbStart()
                check(thumb != null && thumb in 241..267 && pixels.labelPeak(237) > pixels.labelPeak(304)) {
                    "The next label highlighted before the thumb moved across: $thumb"
                }
            }
        }
        render(166).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val top = checkNotNull(pixels.titleStart(row = 0, left = 100)) { "The incoming top row did not slide in" }
                val lower = checkNotNull(pixels.titleStart(row = 4, left = 100)) { "The incoming lower row did not slide in" }
                check(lower > top + 35) { "Rows did not have distinct horizontal offsets: $top, $lower" }
            }
        }
        render(550).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val top = pixels.titleStart(row = 0, left = 40)
                val lower = pixels.titleStart(row = 4, left = 40)
                check(top != null && top == lower && top < 65) { "The rows did not settle to the same left edge" }
                check(pixels.titleStart(row = 13, left = 40) == top && pixels.titleStart(row = 14, left = 40) == null) {
                    "The queue did not show fourteen full rows in a tall viewport"
                }
            }
        }
    } finally {
        scene.close()
    }
}

private fun verifyQueueActionMotion() {
    val entries = List(22) { PlayerQueueEntry("track-$it", if (it == 1) "WWWWWWWWWWWW" else "MMMM", "") }
    val displayed = mutableStateOf(PlayerQueue(entries, entries.reversed(), current = null, random = true))
    val removals = mutableListOf<String>()
    var cleared: List<PlayerQueueEntry>? = null
    val scene = ImageComposeScene(width = 420, height = 480) {
        PlayerQueuePanel(displayed.value, busy = false, error = null, reducedMotion = false, showActual = false,
            onOrderChange = {}, onPlay = {}, onRemove = { removals += it }, onMove = { _, _ -> }, onClear = { cleared = it })
    }
    try {
        var frame = 0L
        fun advance() = scene.render(frame.also { frame += 16_666_667L })
        fun draw(frames: Int) = repeat(frames) { advance().close() }
        fun tap(x: Float, y: Float) {
            scene.sendPointerEvent(PointerEventType.Press, Offset(x, y), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, Offset(x, y), type = PointerType.Touch)
        }
        fun opacity(xs: IntRange, ys: IntRange): Int = advance().use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                xs.maxOf { x -> ys.maxOf { y -> pixels.getColor(x, y) ushr 24 } }
            }
        }

        draw(4)
        tap(380f, 124f)
        check(removals == listOf(entries[1].id)) { "The delete action did not target its visible song" }
        check(opacity(126..155, 112..136) > 220) { "The row left before the host confirmed its removal" }
        val remaining = entries - entries[1]
        displayed.value = PlayerQueue(remaining, remaining.reversed(), remaining.last().id, random = true)
        draw(4)
        val exitOpacity = opacity(126..155, 112..136)
        check(exitOpacity in 30..225) { "The removed random-order row did not fade out: $exitOpacity" }
        draw(22)
        check(opacity(126..155, 112..136) == 0) { "The removed song remained after its transition" }

        tap(350f, 23f)
        check(opacity(296..296, 48..479) == 0) { "Locating a distant track jumped to it in the first frame" }
        val peak = List(100) { opacity(296..296, 48..479) }.max()
        check(peak > 50) { "The current song did not scroll into view and pulse: $peak" }
        check(opacity(296..296, 48..479) in 26..33) { "The locate pulse did not settle to the playing highlight" }

        tap(390f, 23f)
        draw(30)
        check(cleared == null) { "The animated clear prompt bypassed confirmation" }
        tap(390f, 68f)
        check(cleared == remaining) { "The clear prompt sent the wrong snapshot" }
        draw(28)
        check(opacity(50..82, 160..320) > 220) { "The queue left before the host confirmed clear" }
        displayed.value = PlayerQueue(emptyList(), emptyList(), null, random = true)
        draw(4)
        val clearingOpacity = opacity(50..82, 155..245)
        check(clearingOpacity in 30..225) { "Clearing did not animate the outgoing queue: $clearingOpacity" }
        draw(24)
        check(opacity(50..82, 155..245) == 0 && opacity(16..100, 58..90) > 90) {
            "Clearing did not settle on the empty message"
        }
    } finally {
        scene.close()
    }
}
