package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.*
import org.jetbrains.skia.Bitmap
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifyPlayerSeekPreview() {
    val chorus = "Long chorus ".repeat(12).trim()
    val document = LyricDocument(listOf(
        LyricLine(0, 2_000, listOf(LyricWord("Intro", 0, 2_000, timed = false))),
        LyricLine(6_000, 11_000, listOf(LyricWord("Harmony", 6_000, 11_000)), background = true),
        LyricLine(7_123, 11_000, listOf(LyricWord("Sing ", 7_123, 9_000), LyricWord("along", 9_000, 11_000))),
        LyricLine(15_000, 25_000, listOf(LyricWord(chorus, 15_000, 25_000))),
    ), LyricDocument.Origin.TTML)
    val presentation = LyricsPresentation(trackKey = "test", document = document, durationMs = 32_000, offsetMs = 1_000)
    val resolver = PlayerSeekPreviewResolver(document, 1_000, 32_000)
    check(resolver.resolve(0f, true).lyric == null)
    check(resolver.resolve(.25f, true).positionMs == 7_000L)
    check(resolver.resolve(.375f, true).lyric == null)
    check(resolver.resolve(1f, true).lyric == null)
    check(PlayerSeekPreviewResolver(document, -500, 32_000).resolve(.03f, true).positionMs == 0L)

    val shift = mutableStateOf(false)
    val window = object : WindowInfo {
        override val isWindowFocused = true
        override val keyboardModifiers get() = PointerKeyboardModifiers(isShiftPressed = shift.value)
    }
    val seeks = mutableListOf<Long>()
    val scene = ImageComposeScene(width = 320, height = 300) {
        CompositionLocalProvider(LocalWindowInfo provides window) {
            PlayerControls(presentation, AmllPlayerStyle(840f, 600f), RenderOptions(), Modifier.fillMaxSize(),
                onPlayback = { PlaybackClock.Sample(4_000, false, 0, 1f) }, onSeek = seeks::add,
                onTransport = {}, readVolume = { null }, onVolume = {}, readMode = { null }, onMode = {}) {
                Spacer(Modifier.height(60.dp))
            }
        }
    }
    try {
        var time = 0L
        fun frame() = scene.render(time.also { time += 16_666_667 })
        fun nodes() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
        fun rail() = nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("播放进度") }
        fun progress() = rail().config[SemanticsProperties.ProgressBarRangeInfo].current
        frame().close()
        val y = rail().boundsInRoot.center.y
        check(y >= 60)
        fun bubble() = nodes().filter { it.positionInRoot.y < y && SemanticsProperties.Text in it.config }
        fun text() = bubble().joinToString("") { it.config[SemanticsProperties.Text].single().text }
        fun width() = frame().use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                (0 until bitmap.width).count { bitmap.getColor(it, y.toInt() - 35) ushr 24 > 128 }
            }
        }
        fun pointer(type: PointerEventType, x: Int, held: Boolean = shift.value, secondary: Boolean = false) {
            scene.sendPointerEvent(type, Offset(x.toFloat(), y), timeMillis = time / 1_000_000,
                buttons = PointerButtons(isPrimaryPressed = secondary || type != PointerEventType.Release,
                    isSecondaryPressed = secondary && type == PointerEventType.Press),
                button = when {
                    secondary -> PointerButton.Secondary
                    type == PointerEventType.Move -> null
                    else -> PointerButton.Primary
                },
                keyboardModifiers = PointerKeyboardModifiers(isShiftPressed = held))
            frame().close()
        }

        pointer(PointerEventType.Press, 100)
        repeat(12) { frame().close() }
        check(text() == "0:10 · Sing along") { text() }
        shift.value = true
        frame().close()
        check(text() == "0:08 · Sing along" && abs(progress() * 32_000 - 8_123) < .01f)
        shift.value = false
        frame().close()
        check(progress() == .3125f && seeks.isEmpty())
        val short = width()
        pointer(PointerEventType.Move, 200)
        check(text() == "0:20 · $chorus")
        val layouts = mutableListOf<TextLayoutResult>()
        bubble().forEach { it.config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
        with(layouts.first()) {
            check(getLineEnd(0, visibleEnd = true) == "0:20".length && getLineRight(0) <= size.width)
        }
        check(layouts.last().lineCount == 1 && layouts.last().isLineEllipsized(0))
        val growing = List(5) { width() }
        check(growing.last() in (short + 1)..319) { "Expected intermediate bubble widths: $short -> $growing" }
        pointer(PointerEventType.Move, 140)
        check(text() == "0:14") { "A gap retained a lyric: ${text()}" }
        val shrinking = List(13) { width() }
        check(shrinking.first() < 320 && shrinking.last() in 1 until short) { "Stale width target: $shrinking" }
        pointer(PointerEventType.Release, 140, held = true)
        pointer(PointerEventType.Press, 100)
        pointer(PointerEventType.Release, 100, held = true)
        shift.value = true
        pointer(PointerEventType.Press, 100)
        pointer(PointerEventType.Move, 200)
        check(progress() == .5f && text() == "0:16 · $chorus") {
            "Shift drag: ${progress()}, ${text()}, seeks=$seeks"
        }
        pointer(PointerEventType.Release, 200, held = false)
        check(seeks == listOf(14_000L, 8_123L, 20_000L)) { "Release modifiers were ignored: $seeks" }
        pointer(PointerEventType.Press, 250)
        repeat(13) { frame().close() }
        check(width() == 320 && progress() == .5f)
        pointer(PointerEventType.Press, 250, secondary = true)
        check(text().isEmpty() && progress() == .625f)
        frame().use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                val end = (0 until bitmap.width).last { bitmap.getColor(it, y.toInt()) ushr 24 > 128 }
                check(end in 158..165) { "Cancel returned from the pointer instead of the visible line start: $end" }
            }
        }
        pointer(PointerEventType.Release, 250, secondary = true)
        pointer(PointerEventType.Release, 250)
        check(seeks.size == 3)
    } finally {
        scene.close()
    }
}
