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
import com.google.gson.JsonParser
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import io.github.gaboron.amllspw.host.AmllPreferences
import io.github.gaboron.amllspw.host.OriginalMenu
import io.github.gaboron.amllspw.telemetry.Feature
import io.github.gaboron.amllspw.lyrics.*
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.timeline.LyricTimeline
import io.github.gaboron.amllspw.ui.*
import java.nio.file.Path
import java.util.function.Consumer
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import kotlin.math.abs

internal fun verifyOriginalPlayer() {
    val ordinary = RenderOptions(blur = false, scale = false, spring = false, glow = false, translation = false,
        romanization = false, romanizationFirst = true, japaneseRubyMode = JapaneseRubyMode.BOTH, automaticVocalRoles = true,
        reducedMotion = true, immersiveCover = true, coloredLyrics = true, rainbowLyrics = true, brightHdrLyrics = true,
        typography = LyricTypography(LyricFontWeight.HEAVY, 64))
    val session = OriginalSettings()
    val effective = ordinary.forSession(session)
    check(!ordinary.centerCoverWithoutLyrics && effective.centerCoverWithoutLyrics)
    check(effective.rebuildPlayerPage && effective.blur && effective.scale && effective.spring && effective.glow)
    check(effective.translation && effective.romanization && !effective.romanizationFirst && !effective.reducedMotion)
    check(!effective.usesColoredInk && !effective.requestsHdr && !effective.immersiveCover && !effective.automaticVocalRoles &&
        effective.japaneseRubyMode == JapaneseRubyMode.OFF && effective.typography.weight.fontWeight.weight == 600)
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
    verifyOriginalPlayerPreference()
    verifyOriginalShaders(art, song.palette)
    verifyOriginalMotion(processed)
    verifyOptionalCoverCentering(song)
    verifyOriginalControls(song, portrait = false)
    verifyOriginalControls(song, portrait = true)
    println("Original AMLL: isolated settings, lyric availability, cover centering, timing, backgrounds, menu and exit passed")
}

@OptIn(UnstableSpwWorkshopApi::class)
private fun verifyOriginalPlayerPreference() {
    val json = checkNotNull(AmllPreferences::class.java.getResourceAsStream("/preference_config.json"))
        .bufferedReader().use { it.readText() }
    check("切换原生 AMLL" !in json && "toggleOriginal" !in json) {
        "Obsolete toggleOriginal button still present in preference_config.json"
    }
    val root = JsonParser.parseString(json).asJsonObject
    val stageItem = root.getAsJsonArray("configs")
        .flatMap { it.asJsonObject.getAsJsonArray("preferences") }
        .map { it.asJsonObject }
        .single { it.get("key")?.asString == AmllPreferences.PLAYER_STAGE }
    val rubyGroup = root.getAsJsonArray("configs").map { it.asJsonObject }
        .single { it.get("title").asString == "注音与音译" }
    val rubyKeys = rubyGroup.getAsJsonArray("preferences").map { it.asJsonObject.get("key").asString }
    check(rubyKeys == listOf(
        "romanization",
        "romanization_first",
        AmllPreferences.JAPANESE_RUBY_MODE,
        "automatic_cantonese_ruby",
        "automatic_korean_ruby",
    )) { "Unexpected ruby group keys: $rubyKeys" }
    val japaneseModeItem = rubyGroup.getAsJsonArray("preferences").map { it.asJsonObject }
        .single { it.get("key").asString == AmllPreferences.JAPANESE_RUBY_MODE }
    check(japaneseModeItem.getAsJsonArray("entries").map { it.asString } == listOf("不显示", "罗马音", "振假名", "两者都显示"))
    check(japaneseModeItem.getAsJsonArray("entry_values").map { it.asString } == listOf("off", "roman", "furigana", "both"))
    check(japaneseModeItem.get("default_value").asString == JapaneseRubyMode.DEFAULT.key)
    check(JapaneseRubyMode.migrate(false, false, true) == JapaneseRubyMode.ROMAN)
    check(JapaneseRubyMode.migrate(false, false, false) == JapaneseRubyMode.OFF)
    check(JapaneseRubyMode.migrate(false, true, false) == JapaneseRubyMode.FURIGANA)
    check(JapaneseRubyMode.migrate(false, true, true) == JapaneseRubyMode.FURIGANA)
    check(JapaneseRubyMode.migrate(true, false, false) == JapaneseRubyMode.ROMAN)
    check(JapaneseRubyMode.migrate(true, true, false) == JapaneseRubyMode.BOTH)
    val entries = stageItem.getAsJsonArray("entries").map { it.asString }
    val values = stageItem.getAsJsonArray("entry_values").map { it.asString }
    check(entries.size == values.size) { "player_stage entries/values mismatch" }
    check(values[0] == PlayerStage.DEFAULT.key && values[1] == PlayerStage.ORIGINAL_KEY) {
        "Expected original right after default, got $values"
    }
    check(entries[1] == "原生 AMLL") { "Unexpected label for original stage: ${entries[1]}" }
    check(stageItem.get("default_value").asString == PlayerStage.DEFAULT.key)
    check(PlayerStage.entries.map { it.key } == listOf(
        "default", "vinyl", "tape", "prism", "neon", "poster", "orrery", "comic", "harbor", "sunlit", "vector",
    )) { "PlayerStage ordinals shifted; telemetry style bitmask depends on existing order" }

    val stores = mutableMapOf(
        AmllPreferences.FILE to mutableMapOf<String, Any>(AmllPreferences.PLAYER_STAGE to PlayerStage.ORIGINAL_KEY),
    )
    val store = stores.getValue(AmllPreferences.FILE)
    var failSave = false
    val listeners = mutableListOf<Consumer<ConfigHelper>>()
    fun helper(name: String): ConfigHelper {
        val data = stores.getOrPut(name) { mutableMapOf() }
        return object : ConfigHelper {
            @Suppress("UNCHECKED_CAST")
            override fun <T> get(key: String, defaultValue: T): T = (data[key] as? T) ?: defaultValue
            override fun set(key: String, value: Any) { data[key] = value }
            override fun save(): Boolean = !failSave
            override fun reload(): Boolean = true
            override fun getConfigPath(): Path = Path.of(name)
        }
    }
    val configs = mutableMapOf<String, ConfigHelper>()
    val manager = object : ConfigManager {
        override fun getConfig(): ConfigHelper = getConfig(AmllPreferences.FILE)
        override fun getConfig(fileName: String): ConfigHelper = configs.getOrPut(fileName) { helper(fileName) }
        override fun addConfigChangeListener(listener: Consumer<ConfigHelper>) { listeners += listener }
        override fun addConfigChangeListener(fileName: String, listener: Consumer<ConfigHelper>) { listeners += listener }
        override fun removeConfigChangeListener(listener: Consumer<ConfigHelper>) { listeners -= listener }
    }
    AmllPreferences(manager).use { prefs ->
        var changes = 0
        prefs.onOriginalChange = { changes++ }
        check(prefs.originalPlayer.value)
        check(prefs.options.value.stage == PlayerStage.DEFAULT && !prefs.options.value.rebuildPlayerPage)
        val effective = prefs.options.value.forSession(OriginalSettings())
        val enabled = Feature.enabled(effective)
        check((enabled and (Feature.PAGE or Feature.ORIGINAL)) == (Feature.PAGE or Feature.ORIGINAL))
        check((enabled and Feature.STAGE) == 0)

        // Updating another preference keeps the original-player state and propagates overlay flags.
        store["bad_apple"] = true
        store["dynamic_loudness"] = true
        prefs.reload()
        check(changes == 0 && prefs.originalPlayer.value)
        check(prefs.options.value.badApple && prefs.options.value.dynamicVolume)

        failSave = true
        check(runCatching { prefs.setPlayerStage(PlayerStage.DEFAULT.key) }.isFailure)
        check(store[AmllPreferences.PLAYER_STAGE] == PlayerStage.ORIGINAL_KEY && prefs.originalPlayer.value)
        check(changes == 0)

        failSave = false
        prefs.setPlayerStage(PlayerStage.DEFAULT.key)
        check(store[AmllPreferences.PLAYER_STAGE] == PlayerStage.DEFAULT.key && !prefs.originalPlayer.value)
        check(changes == 1)

        prefs.setPlayerStage(PlayerStage.VINYL.key)
        check(!prefs.originalPlayer.value && prefs.options.value.stage == PlayerStage.VINYL)
        check(changes == 1)

        prefs.setPlayerStage(PlayerStage.ORIGINAL_KEY)
        check(prefs.originalPlayer.value && prefs.options.value.stage == PlayerStage.DEFAULT)
        check(changes == 2)

        // Master romanization switch controls visibility across languages; legacy Japanese keys migrate when absent.
        store.remove(AmllPreferences.JAPANESE_RUBY_MODE)
        store["romanization"] = false
        store["automatic_japanese_ruby"] = false
        store["automatic_furigana"] = true
        prefs.reload()
        check(!prefs.options.value.romanization)
        check(prefs.options.value.japaneseRubyMode == JapaneseRubyMode.FURIGANA)
        prefs.setRomanization(true)
        check(store["romanization"] == true && prefs.options.value.romanization)
        prefs.setJapaneseRubyMode(JapaneseRubyMode.BOTH)
        check(store[AmllPreferences.JAPANESE_RUBY_MODE] == "both" && prefs.options.value.japaneseRubyMode == JapaneseRubyMode.BOTH)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyOptionalCoverCentering(song: LyricsPresentation) {
    val notice = LyricLine(0, 2000, listOf(LyricWord("纯音乐，请欣赏", 0, 2000)))
    val instrumental = song.copy(document = LyricDocument(listOf(notice), LyricDocument.Origin.HOST))
    val current = mutableStateOf(instrumental)
    val enabled = mutableStateOf(false)
    val scene = ImageComposeScene(width = 640, height = 400) {
        val options = RenderOptions(rebuildPlayerPage = true, reducedMotion = true, centerCoverWithoutLyrics = enabled.value)
        PlayerPage(current.value, options, Modifier, onPlayback = { PlaybackClock.Sample(0, true, 0, 1f) },
            onSeek = {}, onTransport = {}, lyrics = {})
    }
    var time = 0L
    fun cover(hidden: Boolean): Offset {
        repeat(3) { scene.render(time.also { time += 32_000_000L }).close() }
        val toggle = if (hidden) "显示歌词" else "隐藏歌词"
        val bounds = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            .single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(toggle) }.boundsInWindow
        check((abs(bounds.center.x - 320f) <= 1f) == hidden) { "Unexpected cover position: $bounds" }
        return bounds.center
    }
    try {
        cover(false)
        enabled.value = true
        val center = cover(true)
        scene.sendPointerEvent(PointerEventType.Press, center, buttons = PointerButtons(isPrimaryPressed = true),
            button = PointerButton.Primary)
        scene.sendPointerEvent(PointerEventType.Release, center, buttons = PointerButtons(), button = PointerButton.Primary)
        cover(false)
        current.value = instrumental.copy(title = "Updated")
        cover(false)
        current.value = instrumental.copy(trackKey = "next")
        cover(true)
        current.value = song.copy(trackKey = "next")
        cover(false)
        current.value = song.copy(document = LyricDocument.EMPTY)
        cover(true)
        enabled.value = false
        cover(false)
    } finally { scene.close() }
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
private fun verifyOriginalControls(song: LyricsPresentation, portrait: Boolean) {
    val settings = mutableStateOf<OriginalSettings?>(OriginalSettings(background = OriginalBackground.SOLID, staticBackground = true))
    val commands = mutableListOf<String>()
    var togetherRequests = 0
    var seek = -1L
    var volume = -1f
    var mode = ""
    val width = if (portrait) 420 else 880
    val height = if (portrait) 810 else 580
    val current = mutableStateOf(song)
    val scene = ImageComposeScene(width = width, height = height) {
        settings.value?.let { active ->
            val options = active.renderOptions()
            val visibility = rememberPlayerLyricVisibility(current.value, options)
            PlayerPage(current.value, options, Modifier, lyricsHidden = visibility.hidden,
                onPlayback = { PlaybackClock.Sample(1500, true, 0L, 1f) }, onSeek = { seek = it }, onTransport = { commands += it },
                readVolume = { .5f }, onVolume = { volume = it }, readMode = { "Circle" }, onMode = { mode = it },
                pageMenu = { size -> OriginalMenu(size, active, visibility) { settings.value = it } },
                onTogether = { togetherRequests++ },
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
    fun findLabel(text: String) = nodes().firstOrNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
    }
    fun label(text: String) = findLabel(text) ?: error("Missing menu command $text")
    fun back() {
        val header = nodes().first { it.config.getOrNull(SemanticsActions.OnClick)?.label == "返回上一级" }
        click(header.boundsInWindow.center)
        repeat(16) { render() }
    }
    try {
        repeat(4) { render() }
        val start = control("歌曲封面").boundsInWindow
        val empty = song.copy(trackKey = "instrumental", document = LyricDocument.EMPTY)
        current.value = empty.copy(loading = true)
        repeat(3) { render() }
        control("隐藏歌词")
        current.value = empty
        val positions = List(15) {
            render()
            val cover = control("歌曲封面").boundsInWindow
            if (portrait) {
                val title = nodes().filter { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == song.title } == true
                }
                check(title.none { it.boundsInWindow.overlaps(cover) }) { "Portrait cover overlaps song title: $cover" }
            }
            cover
        }
        val centered = positions.last()
        val progress = control("播放进度").boundsInWindow
        check(abs(centered.center.x - width / 2f) < 1f && abs(progress.center.x - width / 2f) < 2f) {
            "Unexpected alignment at width $width: cover=$centered, progress=$progress"
        }
        check(positions.any { it.center.x > start.center.x + 1 && it.center.x < centered.center.x - 1 })
        if (portrait) check(centered.width > start.width * 2)
        control("显示歌词")
        current.value = empty.copy(trackKey = song.trackKey, loading = true)
        repeat(3) { render() }
        control("显示歌词")
        current.value = song
        repeat(16) { render() }
        check(abs(control("歌曲封面").boundsInWindow.center.x - start.center.x) < 1f)
        control("隐藏歌词")
        val together = control("一起听").boundsInWindow.center
        check(if (portrait) together.x > control("隐藏歌词").boundsInWindow.center.x else together.x < width / 2)
        click(together)
        check(togetherRequests == 1 && commands.isEmpty())
        val cover = OriginalLayout(AmllPlayerStyle(width.toFloat(), height.toFloat(), original = true),
            checkNotNull(settings.value), false).header
        for (x in listOf(.15f, .5f, .85f)) click(Offset(cover.left + cover.width * x, cover.center.y))
        check(commands == listOf("previous", "pause", "next")) { commands }
        if (!portrait) {
            click(control("播放进度").boundsInWindow.center)
            click(control("音量").boundsInWindow.center)
            click(control("循环播放").boundsInWindow.center)
            check(seek == 4500L && volume == .5f && mode == "RepeatOne") { "seek=$seek volume=$volume mode=$mode" }
        }
        click(Offset(width * .7f, height * .45f), true)
        repeat(4) { render() }
        check(findLabel("退出原生 AMLL") == null) { "A secondary click opened the Easter egg menu" }
        click(control("原生 AMLL 菜单").boundsInWindow.center)
        repeat(14) { render() }
        click(label("显示翻译").boundsInWindow.center)
        check(settings.value?.translation == false)
        repeat(4) { render() }
        click(label("显示歌词").boundsInWindow.center)
        repeat(14) { render() }
        control("显示歌词")
        click(label("背景效果").boundsInWindow.center)
        repeat(16) { render() }
        click(control("背景 Mesh").boundsInWindow.center)
        repeat(10) { render() }
        click(control("渲染分辨率 75%").boundsInWindow.center)
        check(settings.value?.effects?.scale == .75f)
        if (portrait) {
            click(control("背景 Titanium").boundsInWindow.center)
            repeat(8) { render() }
            click(control("金属化").boundsInWindow.center)
            check(settings.value?.effects?.metalness in 49..51)
            click(control("背景 纯色").boundsInWindow.center)
            repeat(8) { render() }
            check(findLabel("渲染分辨率") == null)
        }
        repeat(4) { render() }
        back()
        click(label("歌词样式").boundsInWindow.center)
        repeat(16) { render() }
        click(control("字体 无衬线").boundsInWindow.center)
        check(settings.value?.font == OriginalFont.SANS)
        click(control("字重 900").boundsInWindow.center)
        check(settings.value?.weight == LyricFontWeight.HEAVY)
        click(control("歌词大小 极小").boundsInWindow.center)
        check(settings.value?.size == OriginalSize.TINY)
        repeat(8) { render() }
        check(control("歌词大小 极小").config[SemanticsProperties.Selected])
        check(!control("歌词大小 中").config[SemanticsProperties.Selected])
        back()
        click(label("封面与控件").boundsInWindow.center)
        repeat(16) { render() }
        fun optionGap() = label("显示歌名").boundsInWindow.center.y - control("控制区 频谱").boundsInWindow.center.y
        val collapsed = optionGap()
        click(control("控制区 频谱").boundsInWindow.center)
        check(settings.value?.controls == OriginalControls.SPECTRUM)
        val heights = List(9) { render(); optionGap() }
        check(heights.last() > collapsed + 80 && heights.any { it > collapsed + 1 && it < heights.last() - 1 }) {
            "Spectrum settings did not expand gradually: $collapsed -> $heights"
        }
        click(control("频谱范围 40–16000 Hz").boundsInWindow.center)
        check(settings.value?.frequencyRange == OriginalFrequencyRange.FULL)
        click(control("控制区 播放按钮").boundsInWindow.center)
        check(settings.value?.controls == OriginalControls.BUTTONS)
        val closing = List(12) { render(); optionGap() }
        check(kotlin.math.abs(closing.last() - collapsed) < 2 && closing.any { it > collapsed + 1 && it < heights.last() - 1 }) {
            "Spectrum settings did not fold back to $collapsed: $closing"
        }
        check(findLabel("频谱范围") == null)
        back()
        click(label("恢复上游默认设置").boundsInWindow.center)
        check(settings.value == OriginalSettings())
        repeat(4) { render() }
        click(label("退出原生 AMLL").boundsInWindow.center)
        check(settings.value == null)
    } finally { scene.close() }
}
