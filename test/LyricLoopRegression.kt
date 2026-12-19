package io.github.gaboron.amllspw.verify

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.timeline.LyricLoop
import io.github.gaboron.amllspw.timeline.LyricLoopPlayback
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.NativeLyricsSurface
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.lyricContextMenuGesture
import org.jetbrains.skia.Bitmap

internal fun verifyLyricLoop() {
    verifyNativeTime()
    val document = LyricDocument(listOf(
        LyricLine(500, 1_500, listOf(LyricWord("Alpha", 500, 1_500)), group = 0),
        LyricLine(2_000, 3_000, listOf(LyricWord("Beta", 2_000, 3_000)), duet = true, group = 1),
    ), LyricDocument.Origin.TTML)
    val a = LyricLoop(0)
    val pair = a.pick(1, document)
    check(pair.pick(1, document).pick(0, document) == a)
    val clock = PlaybackClock { 0L }
    clock.seed("song", 3_199, true)
    val playback = LyricLoopPlayback(pair, document)
    fun target() = playback.target(clock.sample("song"), 200, 10_000)
    check(target() == null)
    clock.playing("song", false)
    clock.sync("song", 3_200)
    check(target() == null)
    clock.playing("song", true)
    check(target() == 700L)
    clock.expectSeek("song", 700)
    clock.sync("song", 3_250)
    check(target() == null) { "Repeated seek before host confirmation" }
    clock.sync("song", 700, seek = true)
    check(target() == null)
    clock.sync("song", 3_200, seek = true)
    check(target() == 700L)
    val single = LyricLoopPlayback(a.pick(0, document), document)
    check(single.target(clock.sample("song"), -600, 0) == 0L)
    verifyLoopClicks(document)
    println("Lyric loop: timing, seek confirmation, duet gutters and cancellation passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyLoopClicks(document: LyricDocument) {
    val selection = mutableStateOf<LyricLoop?>(null)
    val presentation = LyricsPresentation(trackKey = "song", document = document)
    val options = RenderOptions(blur = false, glow = false, scale = false, reducedMotion = true, hideFooter = true)
    val seeks = mutableListOf<Long>()
    val scene = ImageComposeScene(width = 400, height = 300) {
        val modifier = Modifier.lyricContextMenuGesture("song") { error("Loop clicks opened the context menu") }
        NativeLyricsSurface(presentation, options, modifier, { 800 }, seeks::add, true,
            onPlaying = { false }, loop = selection.value, onLoopPoint = { index ->
                selection.value = index?.let { selection.value?.pick(it, document) ?: LyricLoop(it) }
            })
    }
    try {
        var time = 0L
        fun frame() = scene.render(time.also { time += 16_666_667L }).use { Bitmap.makeFromImage(it) }
        fun Bitmap.ink(columns: IntRange) = (0 until height).filter { y ->
            columns.any { x -> getColor(x, y) ushr 24 > 30 }
        }
        fun click(point: Offset, button: PointerButton) {
            scene.sendPointerEvent(PointerEventType.Press, point, timeMillis = time / 1_000_000,
                buttons = PointerButtons(isPrimaryPressed = button == PointerButton.Primary,
                    isTertiaryPressed = button == PointerButton.Tertiary), button = button)
            frame().close()
            scene.sendPointerEvent(PointerEventType.Release, point, timeMillis = time / 1_000_000,
                buttons = PointerButtons(), button = button)
            frame().close()
        }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (frame().use { it.ink(30..160).isEmpty() }) {
            check(System.nanoTime() < deadline) { "No lyrics rendered" }
            Thread.sleep(5)
        }
        val baseline = frame().use { it.ink(30..369) }
        val left = frame().use { Offset(60f, it.ink(30..160).average().toFloat()) }
        val right = frame().use { Offset(340f, it.ink(240..369).average().toFloat()) }
        check(left.y.isFinite() && right.y.isFinite()) { "Missing duet ink at $left or $right" }
        click(left, PointerButton.Tertiary)
        check(selection.value == LyricLoop(0))
        val markerA = frame().use { Offset(15f, it.ink(0..19).average().toFloat()) }
        check(markerA.y.isFinite())
        click(markerA, PointerButton.Primary)
        check(selection.value == null)
        click(left, PointerButton.Tertiary)
        check(selection.value == LyricLoop(0)) { "Could not reselect A" }
        click(right, PointerButton.Tertiary)
        check(selection.value == LyricLoop(0, 1)) { "Expected a left-to-right duet selection" }
        scene.sendPointerEvent(PointerEventType.Exit, right)
        repeat(20) { frame().close() }
        val markerB = frame().use {
            check(it.ink(30..369) == baseline) { "Markers changed the lyric layout" }
            check(it.ink(0..19).isNotEmpty())
            Offset(385f, it.ink(380..399).average().toFloat())
        }
        check(markerB.y.isFinite())
        click(markerB, PointerButton.Primary)
        check(selection.value == null)
        click(left, PointerButton.Tertiary)
        click(left, PointerButton.Tertiary)
        check(selection.value == LyricLoop(0, 0))
        val stacked = frame().use { it.ink(0..19) }
        check(stacked.zipWithNext().count { (first, next) -> next - first > 1 } == 1)
        click(Offset(15f, stacked.last() - 5f), PointerButton.Primary)
        check(selection.value == null && seeks.isEmpty())
        frame().use { check(it.ink(0..19).isEmpty() && it.ink(380..399).isEmpty()) }
    } finally {
        scene.close()
    }
}
