package io.github.gaboron.amllspw.verify

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.gaboron.amllspw.lyrics.*
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.timeline.LyricTimeline
import io.github.gaboron.amllspw.ui.*
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

internal fun verifyOriginalPlayer() {
    val ordinary = RenderOptions(blur = false, scale = false, spring = false, glow = false, translation = false,
        romanization = false, romanizationFirst = true, automaticJapaneseRuby = true, automaticVocalRoles = true,
        reducedMotion = true, immersiveCover = true, coloredLyrics = true, rainbowLyrics = true, brightHdrLyrics = true,
        typography = LyricTypography(LyricFontWeight.HEAVY, 64))
    val session = OriginalSettings()
    val effective = ordinary.forSession(session)
    check(effective.rebuildPlayerPage && effective.blur && effective.scale && effective.spring && effective.glow)
    check(effective.translation && effective.romanization && !effective.romanizationFirst && !effective.reducedMotion)
    check(!effective.usesColoredInk && !effective.requestsHdr && !effective.immersiveCover && !effective.automaticVocalRoles &&
        !effective.automaticJapaneseRuby && effective.typography.weight.fontWeight.weight == 600)
    val reloaded = ordinary.copy(translation = true, rebuildPlayerPage = true, enhancedFlow = true)
    check(reloaded.forSession(session) == effective && reloaded.forSession(null) === reloaded)
    check(reloaded.forSession(session.copy(fadeWidth = 1f)).fadePixels(25f) == 25f)
    check(originalMode("Random", true) == "CircleEnd" && originalMode("Circle", false) == "RepeatOne")
    check(OriginalAudioQuality(true, 24, 96000, 2000).label == "高解析度无损")
    check(OriginalAudioQuality(true, 16, 44100, 900).detail == "16 位 / 44.1 kHz")
    check(OriginalAudioQuality(false, 0, 48000, 320).label == "320 kbps")
    check(OriginalAudioQuality(false, 0, 0, 0).label == null)
    check(originalSpring(100, false, false).stiffness == 220f && originalSpring(800, false, false).stiffness == 170f)

    fun line(text: String, start: Long, end: Long, group: Int) =
        LyricLine(start, end, listOf(LyricWord(text, start, end)), group = group)
    val raw = LyricDocument(listOf(
        line("One  two", 1000, 2600, 0).copy(translation = "第一句", romanization = "reading"),
        line("Echo", 950, 3070, 0).copy(background = true),
        line("Three", 3000, 4000, 1),
        line("Four", 4900, 7000, 2),
        line("Five", 6100, 8100, 3).copy(duet = true),
    ), LyricDocument.Origin.TTML)
    val processed = raw.originalLyrics()
    check(processed.lines.map { it.startMs } == listOf(350L, 350L, 3000L, 4300L, 5700L))
    check(processed.lines.take(2).all { it.endMs == 3000L })
    check(processed.lines.first().text == "One two" && processed.lines.first().words.single().startMs == 1000L)
    check(raw.lines.first().text == "One  two" && raw.lines.first().endMs == 2600L)
    val timeline = LyricTimeline(processed, original = true)
    check(timeline.frame(4150).active.isEmpty() && timeline.frame(4150).highlightedGroups == setOf(1))
    check(timeline.frame(7250).highlightedGroups == setOf(2, 3) && timeline.frame(7250).focus == 2)
    check(timeline.frame(8100).highlightedGroups?.isEmpty() == true)
    check(timeline.frame(4050).highlightedGroups == setOf(1))
    val gap = LyricTimeline(raw.copy(lines = listOf(line("A", 0, 500, 0), line("B", 8000, 9000, 1))), true)
    check(gap.frame(600).highlightedGroups?.isEmpty() == true && gap.frame(600).interlude != null)
    val art = Surface.makeRasterN32Premul(64, 64).use { surface ->
        surface.canvas.clear(0xff195593.toInt())
        Paint().use { paint ->
            paint.color = 0xffe2873d.toInt()
            surface.canvas.drawRect(Rect.makeWH(30f, 48f), paint)
            paint.color = 0xff7b648a.toInt()
            surface.canvas.drawCircle(40f, 30f, 14f, paint)
        }
        surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
    }
    val song = LyricsPresentation(trackKey = "test", title = "Nightfall", artist = "Horizons",
        durationMs = 9000L, artwork = art, document = raw)
    verifyOriginalShaders(art, song.palette)
    verifyOriginalMotion(processed)
    verifyOriginalControls(song)
    println("Original AMLL: isolated settings, optimized timing, native backgrounds, cover commands, menu and exit passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyOriginalMotion(document: LyricDocument) {
    lateinit var groups: List<GroupLayout>
    val scene = ImageComposeScene(width = 360, height = 360) {
        groups = layoutLyrics(document, rememberTextMeasurer(), 360, 32f, true, true, true, original = true)
    }
    try {
        scene.render(0L).close()
        for (spring in listOf(true, false)) {
            val viewport = ViewportMotion(original = true).apply { height = 360f }
            fun sample(frame: Int) = viewport.update(groups, if (frame == 0) 0 else 1, if (frame == 0) 1500L else 3200L,
                .025f, frame * 25_000_000L, false, spring = spring).map { it.y.value }
            val start = sample(0)
            val first = sample(1)
            check(first[0] < start[0] && first[1] == start[1]) { "Missing stagger with spring=$spring" }
            for (frame in 2..9) sample(frame)
            val middle = sample(10)
            for (frame in 11..40) sample(frame)
            val end = sample(41)
            check(start[1] > middle[1] && middle[1] > end[1]) { "Abrupt lyric motion with spring=$spring" }
            val next = sample(42)
            check(kotlin.math.abs(next[1] - end[1]) < .02f) { "spring=$spring end=$end next=$next" }
        }
    } finally { scene.close() }
}

private fun verifyOriginalShaders(art: ImageBitmap, palette: List<Int>) {
    for (mode in OriginalBackground.entries.filter { it != OriginalBackground.SOLID }) {
        originalEffect(mode).use { effect ->
            OriginalRenderer(OriginalScene(mode, 41, palette, art), effect).use { renderer ->
                Surface.makeRasterN32Premul(140, 80).use { surface ->
                    fun pixels(time: Float): List<Int> {
                        surface.canvas.clear(0)
                        renderer.draw(surface.canvas, 140f, 80f, time, .25f)
                        return surface.makeImageSnapshot().use { image ->
                            Bitmap.makeFromImage(image).use { bitmap ->
                                List(112) { i -> bitmap.getColor(i % 14 * 10 + 5, i / 14 * 10 + 5) }
                            }
                        }
                    }
                    val first = pixels(0f)
                    check(first.all { it ushr 24 == 255 } && first.distinct().size > 10) { "Blank or incomplete $mode" }
                    check(first == pixels(0f) && first != pixels(2f)) { "Unexpected $mode animation" }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyOriginalControls(song: LyricsPresentation) {
    val settings = mutableStateOf<OriginalSettings?>(OriginalSettings(background = OriginalBackground.SOLID))
    val commands = mutableListOf<String>()
    var seek = -1L
    var volume = -1f
    var mode = ""
    val scene = ImageComposeScene(width = 880, height = 580) {
        settings.value?.let { active ->
            PlayerPage(song, active.renderOptions(), Modifier,
                onPlayback = { PlaybackClock.Sample(1500, true, 0L, 1f) }, onSeek = { seek = it }, onTransport = { commands += it },
                readVolume = { .5f }, onVolume = { volume = it }, readMode = { "Circle" }, onMode = { mode = it },
                onOriginalChange = { settings.value = it }) {
                error("Ordinary lyrics leaked into the original page")
            }
        }
    }
    var time = 0L
    fun render() = scene.render(time.also { time += 50_000_000L }).close()
    fun click(at: Offset, secondary: Boolean = false) {
        val button = if (secondary) PointerButton.Secondary else PointerButton.Primary
        scene.sendPointerEvent(PointerEventType.Press, at, timeMillis = time / 1_000_000,
            buttons = PointerButtons(isPrimaryPressed = !secondary, isSecondaryPressed = secondary), button = button)
        render()
        scene.sendPointerEvent(PointerEventType.Release, at, timeMillis = time / 1_000_000, buttons = PointerButtons(), button = button)
        render()
    }
    fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
    fun control(text: String) = nodes().firstOrNull { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true
    } ?: error("Missing control $text")
    fun label(text: String) = nodes().firstOrNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
    } ?: error("Missing menu command $text")
    try {
        repeat(4) { render() }
        val cover = OriginalLayout(AmllPlayerStyle(880f, 580f, original = true), checkNotNull(settings.value), false).header
        for (x in listOf(.15f, .5f, .85f)) click(Offset(cover.left + cover.width * x, cover.center.y))
        check(commands == listOf("previous", "pause", "next")) { commands }
        click(control("播放进度").boundsInWindow.center)
        click(control("音量").boundsInWindow.center)
        click(control("循环播放").boundsInWindow.center)
        check(seek == 4500L && volume == .5f && mode == "RepeatOne") { "seek=$seek volume=$volume mode=$mode" }
        click(Offset(640f, 100f), true)
        repeat(14) { render() }
        click(label("显示翻译").boundsInWindow.center)
        check(settings.value?.translation == false)
        repeat(4) { render() }
        click(label("显示歌词").boundsInWindow.center)
        check(settings.value?.hideLyrics == true)
        repeat(14) { render() }
        click(label("背景效果　›").boundsInWindow.center)
        repeat(10) { render() }
        click(label("背景　纯色").boundsInWindow.center)
        repeat(10) { render() }
        click(label("渲染分辨率　100%").boundsInWindow.center)
        check(settings.value?.effects?.scale == .75f)
        repeat(4) { render() }
        click(label("‹　返回原生 AMLL").boundsInWindow.center)
        repeat(10) { render() }
        click(label("恢复上游默认设置").boundsInWindow.center)
        check(settings.value == OriginalSettings())
        repeat(4) { render() }
        click(label("退出原生 AMLL").boundsInWindow.center)
        check(settings.value == null)
    } finally { scene.close() }
}
