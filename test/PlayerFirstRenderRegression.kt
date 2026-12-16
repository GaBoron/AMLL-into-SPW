package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.LocalPlayerColor
import io.github.gaboron.amllspw.ui.LyricFontWeight
import io.github.gaboron.amllspw.ui.LyricTypography
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.NativeLyricsSurface
import io.github.gaboron.amllspw.ui.PlayerIcon
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.playerGlassBackdrop
import io.github.gaboron.amllspw.ui.warmPlayerGlass
import io.github.gaboron.amllspw.ui.warmPlayerWindow
import org.jetbrains.skia.Bitmap

internal fun verifyPlayerFirstRender() {
    verifyLyricReflow()
    warmPlayerWindow()
    warmPlayerGlass()
    verifyFirstLyricsAndIcons()
    verifyLiveGlassBackdrop()
    println("Player first render: background lyric layout, shared SVG tint and live backdrop passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyFirstLyricsAndIcons() {
    val line = LyricLine(0, 10_000, listOf(LyricWord("首次歌词 ABC", 0, 10_000, timed = false)))
    val presentation = LyricsPresentation(trackKey = "cold", document = LyricDocument(listOf(line), LyricDocument.Origin.TTML))
    val weight = LyricFontWeight.BOLD
    val options = RenderOptions(blur = false, glow = false, reducedMotion = true,
        typography = LyricTypography(weight, bundledFamily = weight.family))
    val scene = ImageComposeScene(width = 420, height = 240) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            NativeLyricsSurface(presentation, options, Modifier.fillMaxSize(), { 1_000 }, {}, true,
                onPlaying = { false }, onPlaybackRate = { 1f })
            CompositionLocalProvider(LocalPlayerColor provides Color.Red) {
                PlayerIcon("icon_more", "更多", Modifier.offset(330.dp).size(60.dp))
                PlayerIcon("icon_more", "更多", Modifier.offset(330.dp, 70.dp).size(60.dp), alpha = .25f)
            }
        }
    }
    try {
        val deadline = System.nanoTime() + 5_000_000_000L
        var time = 0L
        while (System.nanoTime() < deadline) {
            time += 16_666_667L
            val ready = scene.render(time).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    fun anyPixel(x: IntRange, y: IntRange, match: (Int) -> Boolean) =
                        y.any { row -> x.any { col -> match(pixels.getColor(col, row)) } }
                    val lyrics = anyPixel(25..300, 0..239) { it and 0xff > 30 }
                    val fullIcon = anyPixel(330..389, 0..59) { it == 0xffff0000.toInt() }
                    val fadedIcon = anyPixel(330..389, 70..129) { (it shr 16 and 0xff) in 50..70 && it and 0xffff == 0 }
                    lyrics && fullIcon && fadedIcon
                }
            }
            if (ready) return
            Thread.sleep(5)
        }
        error("The first lyric layout and both tints must reach the canvas")
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyLyricReflow() {
    val line = LyricLine(500, 5000, listOf(LyricWord("Hello", 500, 5000)),
        translation = "A translation long enough to wrap onto several lines")
    val song = LyricsPresentation(trackKey = "reflow", document = LyricDocument(listOf(line), LyricDocument.Origin.TTML))
    val width = mutableStateOf(420)
    val options = mutableStateOf(RenderOptions(translation = false, romanization = false, reducedMotion = true,
        scale = false, glow = false, blur = false, hideFooter = true, typography = LyricTypography(fontSizeSp = 28)))
    val seeks = mutableListOf<Long>()
    val scene = ImageComposeScene(width = 420, height = 300) {
        Box(Modifier.fillMaxSize()) {
            NativeLyricsSurface(song, options.value, Modifier.size(width.value.dp, 300.dp),
                { 1000L }, seeks::add, true, onPlaying = { false }, alignAnchor = 0f)
        }
    }
    try {
        var time = 0L
        fun ink() = scene.render(time.also { time += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                (0 until pixels.height).filter { y ->
                    (0 until pixels.width step 2).any { x -> pixels.getColor(x, y) ushr 24 > 30 }
                }
            }
        }
        fun awaitInk(minRows: Int) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (ink().size < minRows) {
                check(System.nanoTime() < deadline) { "Missing lyric layout after resize" }
                Thread.sleep(5)
            }
        }
        awaitInk(1)
        val initial = ink()
        val point = Offset(55f, initial.average().toFloat())
        for (w in listOf(340, 280, 390, 210)) {
            width.value = w
            options.value = options.value.copy(translation = w != 390, romanization = w == 280)
            check(ink().isNotEmpty()) { "Resize cleared the last complete layout" }
        }
        scene.sendPointerEvent(PointerEventType.Press, point)
        scene.sendPointerEvent(PointerEventType.Release, point)
        awaitInk(initial.size + 20)
        // Single taps are dispatched after the double-tap window.
        val deadline = System.nanoTime() + 2_000_000_000L
        while (seeks.isEmpty() && System.nanoTime() < deadline) {
            ink()
            Thread.sleep(10)
        }
        check(seeks == listOf(500L)) { "The visible lyric must stay seekable during reflow" }
        check(kotlin.math.abs(ink().first() - initial.first()) <= 1) { "Reflow moved the main line away from its anchor" }
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyLiveGlassBackdrop() {
    val color = mutableStateOf(Color.Red)
    var pageDraws = 0
    val scene = ImageComposeScene(width = 120, height = 80) {
        val backdrop = rememberLayerBackdrop()
        Box(Modifier.fillMaxSize()) {
            Canvas(Modifier.fillMaxSize().playerGlassBackdrop(backdrop)) {
                pageDraws++
                drawRect(color.value)
            }
            Box(Modifier.offset(40.dp, 20.dp).size(40.dp).background(Color.Black))
            Box(Modifier.offset(40.dp, 20.dp).size(40.dp)
                .drawBackdrop(backdrop, { RoundedCornerShape(4.dp) }, effects = {}))
        }
    }
    try {
        fun frame(time: Long, expectedColor: Int) {
            scene.render(time).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    check(pixels.getColor(5, 5) == expectedColor && pixels.getColor(60, 40) == expectedColor)
                }
            }
        }
        frame(0L, 0xffff0000.toInt())
        check(pageDraws == 1) { "Recording the glass backdrop must reuse the page drawing" }
        color.value = Color.Blue
        frame(16_666_667L, 0xff0000ff.toInt())
        check(pageDraws == 2) { "The display list must stay live beneath the menu" }
    } finally { scene.close() }
}
