package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.cover.inkContrast
import io.github.gaboron.amllspw.cover.inkLuminance
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.LineLayout
import io.github.gaboron.amllspw.ui.LyricLinePainter
import io.github.gaboron.amllspw.ui.PlayerMediaButtonContent
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.layoutLyrics
import org.jetbrains.skia.Bitmap
import kotlin.math.abs

internal fun verifyPlayerFeedback() {
    verifyWordContrast(0xffc8d4ca.toInt(), 0xff22090f.toInt())
    verifyWordContrast(0xff38302d.toInt(), 0xfff8d8b0.toInt())
    verifyMediaButtonPull(reducedMotion = false)
    verifyMediaButtonPull(reducedMotion = true)
    println("Player feedback: timed lyric contrast, button resistance, spring return and click isolation passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyWordContrast(background: Int, ink: Int) {
    val line = LyricLine(0, 2_000, listOf(LyricWord("MMM ", 0, 800), LyricWord("MMM", 1_000, 2_000)))
    val document = LyricDocument(listOf(line), LyricDocument.Origin.TTML)
    val options = RenderOptions(glow = false, scale = false, reducedMotion = true)
    lateinit var layout: LineLayout
    val scene = ImageComposeScene(width = 455, height = 108) {
        val measurer = rememberTextMeasurer()
        val painter = remember(measurer) { LyricLinePainter(measurer) }
        DisposableEffect(painter) { onDispose { painter.close() } }
        layout = remember(measurer) {
            layoutLyrics(document, measurer, 455, 58f, false, false, false).single().rows.single()
        }
        Canvas(Modifier.fillMaxSize().background(Color(background))) {
            with(painter) { paintLine(layout, 900, options, 1f, Color(ink), 0f, adaptiveInk = true) }
        }
    }
    try {
        scene.render(0L).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                val base = inkLuminance(background)
                fun strongest(word: Int): Double {
                    val rect = layout.words[word].rects.single()
                    var strongest = base
                    for (x in rect.left.toInt() until rect.right.toInt()) {
                        for (y in rect.top.toInt() until rect.bottom.toInt()) {
                            val level = inkLuminance(bitmap.getColor(x, y))
                            if (abs(level - base) > abs(strongest - base)) strongest = level
                        }
                    }
                    return strongest
                }
                val sung = strongest(0)
                val upcoming = strongest(1)
                check(inkContrast(sung, upcoming) >= 2.4 && inkContrast(upcoming, base) >= 2.0) {
                    "Upcoming words need to look lighter or darker while remaining visible"
                }
            }
        }
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyMediaButtonPull(reducedMotion: Boolean) {
    val marker = 0xff16cb75.toInt()
    val center = Offset(90f, 90f)
    var playClicks = 0
    var nextClicks = 0
    val scene = ImageComposeScene(width = 230, height = 200) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Box(Modifier.offset(60.dp, 60.dp)) {
                PlayerMediaButtonContent("Play", 60f, 16f, enabled = true, reducedMotion = reducedMotion,
                    icon = { modifier, _ -> Box(modifier.background(Color(marker))) }, onClick = { playClicks++ })
            }
            Box(Modifier.offset(120.dp, 60.dp)) {
                PlayerMediaButtonContent("Next", 60f, 16f, enabled = true, reducedMotion = reducedMotion,
                    icon = { modifier, _ -> Box(modifier.background(Color.Red)) }, onClick = { nextClicks++ })
            }
        }
    }
    var time = 0L
    fun frame(): Offset {
        time += 16_666_667L
        return scene.render(time).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                var xTotal = 0
                var yTotal = 0
                var pixels = 0
                for (y in 55..125) for (x in 55..125) {
                    if (bitmap.getColor(x, y) != marker) continue
                    xTotal += x
                    yTotal += y
                    pixels++
                }
                check(pixels > 0) { "The playback button disappeared while pulled" }
                Offset(xTotal.toFloat() / pixels + .5f, yTotal.toFloat() / pixels + .5f)
            }
        }
    }
    fun stableFrame(): Offset {
        repeat(4) { frame() }
        return frame()
    }
    fun event(kind: PointerEventType, location: Offset, down: Boolean, button: PointerButton? = null) {
        scene.sendPointerEvent(kind, location, timeMillis = time / 1_000_000L,
            buttons = PointerButtons(isPrimaryPressed = down), button = button)
    }
    fun press() = event(PointerEventType.Press, center, down = true, button = PointerButton.Primary)
    fun move(location: Offset) = event(PointerEventType.Move, location, down = true)
    fun release(location: Offset) = event(PointerEventType.Release, location, down = false, button = PointerButton.Primary)
    try {
        val origin = frame()
        press()
        move(center + Offset(18f, 0f))
        val near = stableFrame() - origin
        move(center + Offset(55f, 0f))
        val far = stableFrame() - origin
        val diagonal = center + Offset(55f, 43f)
        move(diagonal)
        val held = stableFrame() - origin
        if (reducedMotion) {
            check(held.getDistance() < 1f)
        } else {
            check(near.x in 7f..14f && far.x > near.x && far.x - near.x < near.x) {
                "Dragging farther should add less visual travel ($near, $far)"
            }
            check(held.x > 8f && held.y > 7f && held.getDistance() < 28f) {
                "The button should follow diagonally beyond its hit target ($held)"
            }
        }
        release(diagonal)
        val returning = List(32) { frame() - origin }
        if (!reducedMotion) {
            check(returning.any { it.x in 3f..held.x - 3f }) { "The button snapped back on release" }
            check(returning.any { it.x < -1f }) { "The release did not produce a spring rebound" }
        }
        check(returning.last().getDistance() < 1f && playClicks == 0 && nextClicks == 0)

        press()
        move(center + Offset(30f, 0f))
        move(center)
        release(center)
        check(playClicks == 0) { "Returning to the button before release triggered playback" }

        press()
        release(center + Offset(2f, 2f))
        check(playClicks == 1 && nextClicks == 0) { "A normal click was swallowed by the drag handler" }
    } finally { scene.close() }
}
