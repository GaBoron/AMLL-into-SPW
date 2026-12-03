@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package io.github.gaboron.amllspw.verify

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import io.github.gaboron.amllspw.ui.PlayerQueue
import io.github.gaboron.amllspw.ui.PlayerQueueEntry
import io.github.gaboron.amllspw.ui.PlayerQueueMove
import io.github.gaboron.amllspw.ui.PlayerQueuePanel
import io.github.gaboron.amllspw.ui.queueMoveAt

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
    val scene = ImageComposeScene(width = 420, height = 480) {
        PlayerQueuePanel(queue, busy = false, error = null, reducedMotion = true,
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
        val expected = PlayerQueueMove(original[0].id, original[2].id)
        check(moves == listOf(expected)) { "Mouse drag issued the wrong queue move: $moves" }

        drag(92f, 268f, 118f, PointerType.Touch)
        check(moves.size == 1 && selections.size == 2) { "Touch scrolling started a move or played a row" }
        repeat(60) { draw() }
        tap(96f, 123f)
        check(selections.size == 3 && selections.last() != original.first().id) { "Touch swipe did not scroll the list: $selections" }

        fun returnToOriginalStart() {
            tap(302f, 67f)
            tap(94f, 67f)
        }
        returnToOriginalStart()
        drag(382f, 268f, 118f, PointerType.Touch)
        repeat(60) { draw() }
        tap(96f, 123f)
        check(moves.size == 1 && selections.size == 4 && selections.last() != original.first().id) {
            "A quick touch swipe starting on the handle must scroll without reordering"
        }

        returnToOriginalStart()
        drag(382f, 123f, 207f, PointerType.Stylus, hold = true)
        check(moves == listOf(expected, expected)) { "Pen hold and drag did not issue the same queue move: $moves" }
        drag(382f, 123f, 207f, PointerType.Touch, hold = true)
        check(moves == listOf(expected, expected, expected)) { "Touch hold and drag did not reorder the queue: $moves" }
    } finally {
        scene.close()
    }
    println("Player queue: duplicate track identity, random view, mouse drag, touch scroll and pen drag passed")
}
