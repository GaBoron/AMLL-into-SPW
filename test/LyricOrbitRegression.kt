package io.github.gaboron.amllspw.verify

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.LyricOrbit
import io.github.gaboron.amllspw.ui.LyricTypography
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.NativeLyricsSurface
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.layoutLyrics
import org.jetbrains.skia.Bitmap
import kotlin.math.abs

internal fun verifyLyricOrbit() {
    val orbit = LyricOrbit()
    val row = Rect(30f, 280f, 490f, 350f)
    val size = Size(520f, 600f)
    var previous: Offset? = null
    repeat(560) {
        orbit.update(size, .35f, 1f / 60f, playing = true, manual = false, reduced = false)
        val plane = orbit.project(row, 40f, 0f)
        val corner = plane.matrix.map(row.topLeft + Offset(2f, 2f))
        check(plane.contains(corner) && plane.contains(plane.matrix.map(row.center)))
        check(!plane.contains(plane.matrix.map(row.bottomRight + Offset(1f, 1f))))
        check(plane.bounds.left >= -.01f && plane.bounds.right <= size.width + .01f)
        previous?.let { check((corner - it).getDistance() < 12f) { "Camera jumped across the orbit seam" } }
        previous = corner
    }
    val far = orbit.project(row, 40f, 0f)
    check(far.bounds.width < orbit.project(row, 40f, 1f).bounds.width)
    check(!far.contains(far.bounds.topLeft + Offset(.1f, .1f)) ||
        !far.contains(far.bounds.topRight + Offset(-.1f, .1f))) { "An empty corner became clickable" }
    verifyLetterSpacing(orbit)
    verifyOrbitSurface()
    println("3D lyrics: projection, pointer selection, motion and restoration passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyLetterSpacing(orbit: LyricOrbit) {
    val lines = listOf(
        LyricLine(0, 1800, listOf(LyricWord("MMM", 0, 1800))),
        LyricLine(0, 1800, listOf(LyricWord("MMM", 0, 1800, timed = false)), group = 1),
    )
    val scene = ImageComposeScene(width = 520, height = 600) {
        val groups = layoutLyrics(LyricDocument(lines, LyricDocument.Origin.TTML), rememberTextMeasurer(),
            420, 40f, false, false, false, centered = true)
        for (group in groups) {
            val row = group.rows.single()
            val letters = checkNotNull(row.orbitLetters)
            val glyphs = row.words.single().glyphs
            for (time in 0L..1800L step 30) {
                val flight = letters.frame(row, time, 1f)
                val boxes = glyphs.map { checkNotNull(flight[it]).map(it.bounds) }
                check(boxes.zipWithNext().all { (left, right) -> left.right <= right.left + .1f })
                if (time == 900L) {
                    check(boxes[1].width > glyphs[1].bounds.width * 1.9f)
                    val raised = checkNotNull(flight.raised)
                    val projection = orbit.project(Rect(0f, 0f, 420f, row.height), row.emPx, 1f, raised)
                    check(projection.contains(projection.matrix.map(Offset(raised.center.x, raised.top + 1f))))
                }
            }
        }
    }
    try { scene.render(0L).close() } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyOrbitSurface() {
    val line = LyricLine(500, 60_000, listOf(LyricWord("MMMMMMMMMMMM", 500, 850)))
    val song = LyricsPresentation(trackKey = "orbit",
        document = LyricDocument(listOf(line), LyricDocument.Origin.TTML))
    val options = mutableStateOf(RenderOptions(blur = false, glow = false, hideFooter = true,
        typography = LyricTypography(fontSizeSp = 32)))
    check(!options.value.orbitLyrics)
    var playing = false
    var selected: Int? = null
    val scene = ImageComposeScene(width = 520, height = 360) {
        NativeLyricsSurface(song, options.value, Modifier, { 4_000 }, {}, true,
            onPlaying = { playing }, onLoopPoint = { selected = it })
    }
    try {
        var time = 0L
        fun frame(): List<Offset> = scene.render(time.also { time += 50_000_000L }).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                buildList {
                    for (y in 0 until pixels.height step 3) for (x in 0 until pixels.width step 3) {
                        val pixel = pixels.getColor(x, y)
                        if (pixel ushr 24 > 180) {
                            check(pixel and 0xffffff == 0xffffff) { "The orbit introduced colored ink" }
                            add(Offset(x.toFloat(), y.toFloat()))
                        }
                    }
                }
            }
        }
        fun awaitInk(ready: (List<Offset>) -> Boolean): List<Offset> {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline) {
                val ink = frame()
                if (ink.isNotEmpty() && ready(ink)) return ink
                Thread.sleep(5)
            }
            error("Missing lyric layout after changing the orbit setting")
        }
        val flat = awaitInk { true }
        options.value = options.value.copy(orbitLyrics = true)
        val tilted = awaitInk { it != flat }
        check(tilted == frame()) { "The camera moved while paused" }
        playing = true
        repeat(38) { frame() }
        playing = false
        val stopped = frame()
        check(stopped != tilted && stopped == frame())
        // Pick actual ink displaced outside the old flat line, without using the projection formula.
        val centerY = flat.map { it.y }.average().toFloat()
        val point = stopped.maxBy { abs(it.y - centerY) }
        check(abs(point.y - centerY) > 32f)
        scene.sendPointerEvent(PointerEventType.Press, point, timeMillis = time / 1_000_000,
            buttons = PointerButtons(isTertiaryPressed = true), button = PointerButton.Tertiary)
        frame()
        scene.sendPointerEvent(PointerEventType.Release, point, timeMillis = time / 1_000_000,
            buttons = PointerButtons(), button = PointerButton.Tertiary)
        frame()
        check(selected == 0) { "Missed projected lyric at $point" }
        scene.sendPointerEvent(PointerEventType.Exit, point)
        // Let the independent hover highlight fade before comparing only the camera.
        repeat(7) { frame() }
        options.value = options.value.copy(reducedMotion = true)
        playing = true
        val initial = frame()
        val moved = (0 until 12).any { frame() != initial }
        check(moved) { "3D orbit Easter egg should take priority over low-performance mode" }
        playing = false
        options.value = options.value.copy(orbitLyrics = false, reducedMotion = false)
        awaitInk { it == flat }
    } finally {
        scene.close()
    }
}
