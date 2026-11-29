package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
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
import io.github.gaboron.amllspw.cover.immersivePagePalette
import io.github.gaboron.amllspw.cover.inkContrast
import io.github.gaboron.amllspw.cover.inkLuminance
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.ImmersiveControlInk
import io.github.gaboron.amllspw.ui.LineLayout
import io.github.gaboron.amllspw.ui.LyricLinePainter
import io.github.gaboron.amllspw.ui.PlayerSlider
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.layoutLyrics
import org.jetbrains.skia.Bitmap
import kotlin.math.abs

internal fun verifyPlayerFeedback() {
    verifyWordContrast(0xffc8d4ca.toInt(), 0xff22090f.toInt())
    verifyWordContrast(0xff38302d.toInt(), 0xfff8d8b0.toInt())
    verifySliderDrag(reducedMotion = false)
    verifySliderDrag(reducedMotion = true)
    println("Player feedback: timed lyric contrast, spring tracking, exact release and reduced motion passed")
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
private fun verifySliderDrag(reducedMotion: Boolean) {
    val backdrop = 0xffaaaaaa.toInt()
    val ink = immersivePagePalette(listOf(intArrayOf(backdrop))).ink
    val value = mutableStateOf(.2f)
    val preview = mutableStateOf<Float?>(null)
    val committed = mutableListOf<Float>()
    val scene = ImageComposeScene(width = 340, height = 140) {
        Box(Modifier.fillMaxSize().background(Color(backdrop))) {
            ImmersiveControlInk(ink) {
                PlayerSlider(value.value, true, "Seek", reducedMotion, Modifier.offset(20.dp, 80.dp).width(300.dp),
                    displayedValue = preview.value ?: value.value, onPreview = { preview.value = it }, onCommit = {
                        value.value = it
                        committed.add(it)
                    })
            }
        }
    }
    var time = 0L
    fun frame(): Int {
        time += 16_666_667L
        return scene.render(time).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                (20..319).last { x -> bitmap.getColor(x, 92) == ink.primary }
            }
        }
    }
    fun event(kind: PointerEventType, x: Float, down: Boolean, button: PointerButton? = null) {
        scene.sendPointerEvent(kind, Offset(x, 92f), timeMillis = time / 1_000_000L,
            buttons = PointerButtons(isPrimaryPressed = down), button = button)
    }
    try {
        check(frame() in 78..80)
        event(PointerEventType.Press, 80f, down = true, button = PointerButton.Primary)
        repeat(3) { frame() }
        event(PointerEventType.Move, 260f, down = true)
        var moving = frame()
        // The scene schedules a frame to start the Compose animation before it advances time.
        repeat(5) { if (moving <= 80) moving = frame() }
        check(abs(checkNotNull(preview.value) - .8f) < .0001f && committed.isEmpty())
        if (reducedMotion) check(moving in 258..260)
        else check(moving in 81..255) { "Drag fill did not progress through intermediate positions ($moving)" }
        event(PointerEventType.Release, 254f, down = false, button = PointerButton.Primary)
        check(abs(committed.single() - .78f) < .0001f && preview.value == null)
        if (!reducedMotion) check(frame() in moving..253) { "Release jumped past the spring endpoint" }
        repeat(14) { frame() }
        check(frame() in 252..254) { "The spring never settled at the exact committed position" }

        event(PointerEventType.Press, 250f, down = true, button = PointerButton.Primary)
        event(PointerEventType.Move, 336f, down = true)
        repeat(10) { frame() }
        event(PointerEventType.Release, 316f, down = false, button = PointerButton.Primary)
        check(abs(committed.last() - (296f / 300)) < .0001f) { "Elastic translation moved the pointer's input bounds" }
    } finally { scene.close() }
}
