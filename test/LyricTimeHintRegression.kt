package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.*
import org.jetbrains.skia.Bitmap
import kotlin.math.abs

internal fun verifyLyricTimeHint() {
    val pointer = LyricPointerState()
    val point = Offset(80f, 40f)
    val line = ViewportMotion.Hit(Rect(20f, 20f, 300f, 60f), 12_345, 0)
    val next = line.copy(positionMs = 15_000, documentIndex = 1)
    fun hint(ms: Long, row: ViewportMotion.Hit = line) = pointer.timeHint(listOf(row), ms * 1_000_000)

    pointer.onPointerInput(point, false, nowNanos = 0)
    check(hint(0) == null && hint(999) == null)
    pointer.onPointerInput(point, false, nowNanos = 999_000_000)
    check(hint(1_000) == line)
    check(hint(1_200, next) == null && hint(2_200, next) == next)
    pointer.expireHover(3_000_000_000)
    pointer.onPointerInput(point, false, nowNanos = 3_000_000_000)
    check(hint(3_000, next) == null && hint(4_000, next) == null)
    pointer.onPointerInput(point, false, scrolled = true)
    check(hint(4_100) == null && hint(5_100) == line)
    pointer.onPointerInput(point, true)
    check(hint(6_200) == null)
    pointer.onPointerInput(point, false, mouse = false)
    check(hint(7_000) == null && hint(8_000) == null)
    verifyTimeHintBackdrop()
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyTimeHintBackdrop() {
    val line = LyricLine(2_000, 5_000, listOf(LyricWord("Line", 2_000, 5_000)))
    val presentation = LyricsPresentation(trackKey = "hint", offsetMs = 500,
        document = LyricDocument(listOf(line), LyricDocument.Origin.HOST))
    val scene = ImageComposeScene(width = 400, height = 300) {
        // Alternating gray stripes distinguish real background blur from a transparent fill.
        val stripes = Modifier.fillMaxSize().drawBehind {
            drawRect(Color(0xff202020))
            for (x in 0 until 400 step 4) drawRect(Color(0xffa0a0a0), Offset(x.toFloat(), 0f), Size(2f, size.height))
        }
        NativeLyricsSurface(presentation, RenderOptions(reducedMotion = true), stripes,
            { 3_000L }, { error("Hover triggered a seek") }, false, onPlaying = { false })
    }
    try {
        var time = 0L
        fun frame(ms: Long = 16) = scene.render((time + ms * 1_000_000).also { time = it }).use { Bitmap.makeFromImage(it) }
        fun Bitmap.gray(x: Int, y: Int) = getColor(x, y) and 255
        fun Bitmap.stripes(x: Int) = abs(gray(x, 76) - gray(x + 2, 76))
        val deadline = System.nanoTime() + 5_000_000_000
        while (frame().use { pixels -> (30..140).none { x -> (70..145).any { y -> pixels.gray(x, y) > 195 } } }) {
            check(System.nanoTime() < deadline) { "Lyrics did not render" }
            Thread.sleep(5)
        }
        fun move(x: Float) = scene.sendPointerEvent(PointerEventType.Move, Offset(x, 105f))
        move(200f)
        frame().close()
        frame(950).use { check(it.stripes(216) > 100) }
        frame(100).use { pixels ->
            check(pixels.stripes(216) < 10 && pixels.gray(216, 76) in 80..115) { "Missing neutral backdrop blur" }
            check(pixels.stripes(280) > 100) { "Blur escaped the bubble" }
            check((224..252).any { x -> (65..88).any { y -> pixels.gray(x, y) > 200 } }) { "Missing time label" }
        }
        move(201f)
        frame().use { check(it.stripes(216) > 100) }
        move(360f)
        frame().close()
        frame(1_050).use { check(it.stripes(340) < 10) { "Bubble failed to flip at the right edge" } }
        scene.sendPointerEvent(PointerEventType.Exit, Offset(410f, 105f))
        frame().use { check(it.stripes(340) > 100) }
    } finally {
        scene.close()
    }
}
