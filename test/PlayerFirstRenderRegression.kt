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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.snapshots.Snapshot
import io.github.gaboron.amllspw.ui.withWarmupScene
import io.github.gaboron.amllspw.host.PlayerActivation
import java.awt.EventQueue
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.CustomLyricFontLoader
import io.github.gaboron.amllspw.ui.LocalFrostedControls
import io.github.gaboron.amllspw.ui.PlayerSlider
import io.github.gaboron.amllspw.ui.LocalPlayerColor
import io.github.gaboron.amllspw.ui.LyricBlurComposite
import io.github.gaboron.amllspw.ui.LyricFontWeight
import io.github.gaboron.amllspw.ui.LyricGaussianBlur
import io.github.gaboron.amllspw.ui.LyricTypography
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.NativeLyricsSurface
import io.github.gaboron.amllspw.ui.PlayerIcon
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.playerGlassBackdrop
import io.github.gaboron.amllspw.ui.warmPlayerGlass
import io.github.gaboron.amllspw.ui.warmPlayerWindow
import org.jetbrains.skia.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path

/** Host snapshot notifications may arrive on AWT while the offscreen owner is alive. */
@OptIn(ExperimentalComposeUiApi::class)
private fun verifyWarmupThread() {
    val owner = Thread.currentThread()
    val opacity = mutableStateOf(1f)
    val updates = mutableListOf<Pair<Thread, Float>>()
    withWarmupScene(32, 32, content = {
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = opacity.value
            updates.add(Thread.currentThread() to alpha)
        }.background(Color.White))
    }) { scene ->
        scene.render(0L).close()
        EventQueue.invokeAndWait {
            Snapshot.withMutableSnapshot { opacity.value = .5f }
            Snapshot.sendApplyNotifications()
        }
        scene.render(16_666_667L).close()
    }
    check(updates.any { it.second == 1f } && updates.last().second == .5f)
    check(updates.all { it.first === owner }) { "Warmup layer escaped its owner: $updates" }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyEnableSheet() {
    for (initiallyEnabling in listOf(false, true)) {
        val enabling = mutableStateOf(initiallyEnabling)
        val activation = PlayerActivation()
        val stopped = PlayerActivation()
        var installed = 0
        var late = 0
        withWarmupScene(32, 32, content = {
            activation.AfterConfirmation(enabling.value) { installed++ }
            activation.AfterConfirmation(enabling.value) { installed++ }
            if (initiallyEnabling) stopped.AfterConfirmation(enabling.value) { late++ }
        }) { scene ->
            fun frame(i: Long) = scene.render(i * 16_666_667L).close()
            frame(0)
            frame(1)
            check(installed == if (initiallyEnabling) 0 else 1)
            stopped.close()
            enabling.value = false
            frame(2)
            frame(3)
            check(installed == 1 && late == 0)
            enabling.value = true
            frame(4)
            enabling.value = false
            frame(5)
            check(installed == 1 && late == 0)
            activation.close()
        }
    }
}

internal fun verifyPlayerFirstRender() {
    verifyEnableSheet()
    verifyWarmupThread()
    verifyLyricReflow()
    verifyRainbowLyrics()
    warmPlayerWindow()
    warmPlayerGlass()
    verifyFirstLyricsAndIcons()
    verifyLiveGlassBackdrop()
    verifyFrostedSlider()
    verifyCustomFontSelection()
    verifyBlurMask()
    println("Player first render: background lyric layout, rainbow motion, shared SVG tint and live backdrop passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyFrostedSlider() {
    val frost = mutableStateOf(true)
    val progress = mutableStateOf(.5f)
    val scene = ImageComposeScene(width = 160, height = 24) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            CompositionLocalProvider(LocalFrostedControls provides frost.value, LocalPlayerColor provides Color.White) {
                PlayerSlider(progress.value, true, "Seek", true, onCommit = { _, _ -> })
            }
        }
    }
    try {
        fun sample(frame: Long) = scene.render(frame * 16_666_667L).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                check(pixels.getColor(40, 1) == 0xff000000.toInt())
                listOf(40, 120).map { pixels.getColor(it, 12) and 255 }
            }
        }
        val (lit, waiting) = sample(0)
        check(lit in 140..155 && waiting in 65..80) { "Frosted slider: $lit / $waiting" }
        progress.value = 1f
        check(sample(1) == listOf(lit, lit))
        frost.value = false
        check(sample(2).all { it > lit })
    } finally {
        scene.close()
    }
}

private fun verifyBlurMask() {
    val mask = ByteArray(33 * 25)
    mask[12 * 33 + 16] = -1
    val request = LyricBlurComposite.Request(mask, 33, 25, 1.5f, -1, 0, 0)
    LyricGaussianBlur().use { kernel ->
        val bytes = kernel.rgba(mask, request)
        check(bytes.size == request.bytes)
        val samples = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder())
        fun at(x: Int, y: Int): Float {
            val offset = (y * 33 + x) * 8
            val alpha = samples.getShort(offset + 6)
            for (i in 0..4 step 2) check(samples.getShort(offset + i) == alpha)
            return java.lang.Float.float16ToFloat(alpha)
        }
        check(at(16, 12) > at(15, 12) && at(15, 12) > 0f)
        check(at(15, 12) == at(17, 12) && at(15, 12) == at(16, 13))
        val energy = (0 until 25).sumOf { y -> (0 until 33).sumOf { x -> at(x, y).toDouble() } }
        check(energy in .999..1.001)
        val reduced = request.copy(radius = 9f)
        check(kernel.rgba(mask, reduced).size == reduced.bytes)
        kernel.clear()
        check(kernel.rgba(ByteArray(mask.size), request).all { it == 0.toByte() })
    }
}

private fun verifyCustomFontSelection() {
    // Gradle exposes the bundled variable font as a regular file during regression checks.
    val fixture = checkNotNull(CustomLyricFontLoader::class.java.getResource("/fonts/SourceHanSansSC-VF.ttf"))
    val path = Path.of(fixture.toURI())
    CustomLyricFontLoader().use { loader ->
        val light = loader.load(path, LyricFontWeight.EXTRA_LIGHT)
        check(light.weight.weight == 250 && light.name.isNotBlank())
        check(loader.load(path, LyricFontWeight.EXTRA_LIGHT) === light)
        check(loader.fontName(path, LyricFontWeight.BOLD) == light.name)
        val bold = loader.load(path, LyricFontWeight.BOLD)
        check(bold.weight.weight == 700 && bold !== light)
        check(runCatching { loader.load(path.resolveSibling("bad.txt"), LyricFontWeight.BOLD) }.isFailure)
        check(loader.load(path, LyricFontWeight.BOLD) === bold)
        loader.clear()
        check(loader.load(path, LyricFontWeight.BOLD) !== bold)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyRainbowLyrics() {
    val line = LyricLine(0, 20_000, listOf(LyricWord("MMMMMMMMMM", 0, 500), LyricWord("MM", 15_000, 20_000)),
        translation = "A second row of color")
    val song = LyricsPresentation(trackKey = "rainbow", lyricColor = 0xff00ff00.toInt(),
        document = LyricDocument(listOf(line), LyricDocument.Origin.TTML))
    val options = mutableStateOf(RenderOptions(coloredLyrics = true, reducedMotion = true,
        hideFooter = true, typography = LyricTypography(fontSizeSp = 36)))
    val foreground = mutableStateOf<Color?>(null)
    var playing = true
    val scene = ImageComposeScene(width = 560, height = 280) {
        NativeLyricsSurface(song, options.value, Modifier.fillMaxSize(), { 2_000L }, {}, true,
            onPlaying = { playing }, foregroundColor = foreground.value, adaptiveInk = foreground.value != null)
    }
    try {
        var time = 0L
        fun frame() = scene.render(time.also { time += 50_000_000L }).use { Bitmap.makeFromImage(it) }
        val deadline = System.nanoTime() + 5_000_000_000L
        val samples = mutableListOf<Pair<Int, Int>>()
        while (samples.isEmpty()) {
            frame().use { pixels ->
                for (y in 0 until pixels.height step 3) for (x in 0 until pixels.width step 3) {
                    if (pixels.getColor(x, y) == song.lyricColor) samples.add(x to y)
                }
            }
            check(System.nanoTime() < deadline) { "Missing cover-colored lyric" }
            Thread.sleep(5)
        }
        fun colors() = frame().use { pixels -> samples.map { (x, y) -> pixels.getColor(x, y) } }
        fun hasSpectrum(ink: List<Int>): Boolean {
            val colors = ink.map { Color(it) }
            return colors.any { it.red > maxOf(it.green, it.blue) + .08f } &&
                colors.any { it.green > maxOf(it.red, it.blue) + .08f } &&
                colors.any { it.blue > maxOf(it.red, it.green) + .08f }
        }
        options.value = options.value.copy(rainbowLyrics = true)
        val start = colors()
        check(hasSpectrum(start)) { "Rainbow must override cover color within a single line" }
        repeat(9) { frame().close() }
        val moved = colors()
        check(start.indices.count { start[it] != moved[it] } > start.size * .9) {
            "Colors must move even with reduced motion and stable karaoke timing"
        }
        playing = false
        val still = colors()
        check(still == colors()) { "Paused lyrics changed hue" }
        foreground.value = Color.Black
        val dark = colors()
        check(hasSpectrum(dark) && dark.all { Color(it).luminance() < .5f }) {
            "A light backdrop needs a dark rainbow instead of the adaptive foreground"
        }
        foreground.value = null
        options.value = options.value.copy(rainbowLyrics = false)
        check(colors().all { it == song.lyricColor }) { "Disabling the effect lost the cover color" }
    } finally { scene.close() }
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
