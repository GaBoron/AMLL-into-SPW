package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import io.github.gaboron.amllspw.host.CoverPaletteReader
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricSource
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.poetry.PoetryCatalog
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.*
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.util.concurrent.CompletableFuture

private const val frameRate = 30
private const val millisecond = 1_000_000L

private fun line(group: Int, start: Long, end: Long, text: String, ruby: String = "",
    translation: String = "", duet: Boolean = false, background: Boolean = false): LyricLine {
    val tokens = if (text.contains('|')) text.split('|') else text.map(Char::toString)
    val readings = ruby.split('|')
    val beats = List(tokens.size) { index -> if (index == tokens.lastIndex) 2L else 1L }
    val beatLength = (end - start) / beats.sum()
    var time = start
    val words = tokens.mapIndexed { index, token ->
        val timeEnd = if (index == tokens.lastIndex) end else time + beatLength * beats[index]
        LyricWord(token, time, timeEnd, ruby = readings.getOrNull(index).orEmpty()).also { time = timeEnd }
    }
    return LyricLine(start, end, words, translation = translation, duet = duet, background = background, group = group,
        agent = if (duet) "voice2" else "voice1")
}

private fun document(vararg lines: LyricLine) =
    LyricDocument(lines.toList(), LyricDocument.Origin.TTML, source = LyricSource.TTML_FILE)

private fun track(id: String, title: String, artist: String, colors: CoverPaletteReader.Colors, document: LyricDocument) =
    LyricsPresentation(trackKey = "$id|website", title = title, artist = artist, durationMs = 192_000,
        artwork = colors.artwork, backgroundArtwork = colors.backgroundArtwork, palette = colors.palette,
        lyricColor = colors.lyric, lyricGlowColor = colors.glow, document = document)

private data class CaptureState(val presentation: LyricsPresentation, val position: Long, val playing: Boolean = true,
    val generation: Long = 0, val mix: PlayerMix? = null, val translation: Boolean = true, val romanization: Boolean = true)

// The visual model only changes on settings or track transitions, not on every playback tick.
private fun CaptureState.appearance() = copy(position = 0, playing = false, generation = 0)

@OptIn(ExperimentalComposeUiApi::class)
private fun capture(root: File, name: String, seconds: Int, initial: CaptureState, immersive: Boolean = false,
    width: Int = 1248, height: Int = 780, update: (Long) -> CaptureState) {
    val weight = LyricFontWeight.DEFAULT
    val base = RenderOptions(rebuildPlayerPage = true, immersiveCover = immersive, coloredLyrics = true,
        typography = LyricTypography(weight, bundledFamily = weight.family))
    var playback = initial
    var state by mutableStateOf(initial.appearance())
    val directory = File(root, name).apply { check(mkdirs() || isDirectory) }
    val scene = ImageComposeScene(width = width, height = height) {
        val current = state
        val options = base.copy(translation = current.translation, romanization = current.romanization)
        val readPlayback = { playback.let { PlaybackClock.Sample(it.position, it.playing, it.generation, 1f) } }
        PlayerPage(current.presentation, options, Modifier.fillMaxSize(), onPlayback = readPlayback,
            onSeek = {}, onTransport = {}, readVolume = { .62f }, readMode = { "sequence" }, mix = current.mix,
            queue = { side, iconSize -> PlayerMediaButton("播放列表", "queue", side, iconSize) {} }) {
            val framing = LocalPlayerLyricFraming.current
            val lyricOptions = options.copy(typography = options.typography.copy(fontSizeSp = framing.fontSize))
            LyricsScene(current.presentation, lyricOptions, Modifier.fillMaxSize(), {}, framing.color,
                framing.horizontalPaddingDp, mixHandoff = current.mix?.isIncoming(current.presentation.trackKey) == true) { displayed ->
                val lastPlayback = remember(displayed.trackKey) {
                    arrayOf(PlaybackClock.Sample(0, null, 0, null))
                }
                val readLyricPlayback = {
                    lastPlayback[0] = if (displayed.trackKey == playback.presentation.trackKey) readPlayback()
                        else lastPlayback[0].copy(playing = false)
                    lastPlayback[0]
                }
                NativeLyricsSurface(displayed, lyricOptions, Modifier.fillMaxSize(), { readLyricPlayback().positionMs },
                    {}, true, onPlaybackSample = readLyricPlayback, alignPosition = framing.position, alignAnchor = framing.anchor,
                    foregroundColor = framing.color, horizontalPaddingDp = framing.horizontalPaddingDp, adaptiveInk = framing.adaptiveInk)
            }
        }
    }
    try {
        // Let asynchronous font layout and artwork settle before collecting the first published frame.
        repeat(80) { warmup ->
            scene.render(warmup * 33 * millisecond).close()
            Thread.sleep(8)
        }
        println("Recording $name")
        repeat(frameRate * seconds) { frame ->
            val elapsed = frame * 1000L / frameRate
            playback = update(elapsed)
            state = playback.appearance()
            scene.render((3_000 + elapsed) * millisecond).use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.JPEG, 94)).use { encoded ->
                    File(directory, (frame + 1).toString().padStart(4, '0') + ".jpg").writeBytes(encoded.bytes)
                }
            }
        }
        println("Completed $name")
    } finally {
        scene.close()
    }
}

fun main(args: Array<String>) {
    val root = File(args.first())
    val selected = args.drop(1).toSet()
    CoverPaletteReader { id -> CompletableFuture.completedFuture(File(root, "$id.png").readBytes()) }.use { palette ->
        val earthrise = checkNotNull(palette.load("earthrise").get())
        val earthset = checkNotNull(palette.load("earthset").get())
        val reef = checkNotNull(palette.load("cosmic-reef").get())
        val moon = track("moon", "春江花月夜", "张若虚", earthrise, document(
            line(1, 1_150, 3_600, "春江潮水连海平"),
            line(2, 3_730, 6_550, "海上明月共潮生"),
            line(3, 6_730, 9_250, "滟滟随波千万里"),
            line(4, 9_390, 12_250, "何处春江无月明"),
            line(5, 12_410, 15_250, "江流宛转绕芳甸"),
            line(6, 15_410, 18_250, "月照花林皆似霰"),
        ))
        val echo = track("echo", "潮声应答", "多声部示例", earthset, document(
            line(1, 0, 2_400, "潮声越过长夜"),
            line(1, 820, 2_350, "越过长夜", background = true),
            line(2, 2_500, 4_900, "我循月色而来", duet = true),
            line(2, 3_550, 4_800, "循月色而来", duet = true, background = true),
            line(3, 5_000, 7_650, "让这片海回答"),
            line(3, 5_580, 7_500, "让海回答", background = true),
            line(4, 7_800, 10_100, "回声仍在", duet = true),
        ))
        val japanese = track("annotation", "月の光", "翻译与逐字注音示例", earthrise, document(
            line(1, 0, 2_800, "月の光が差す", "tsuki|no|hikari|ga|sa|su", "月光照了进来"),
            line(2, 2_910, 5_430, "夜の海を渡る", "yoru|no|umi|o|wata|ru", "越过夜色中的海"),
            line(3, 5_500, 8_250, "波の音を聞く", "nami|no|oto|o|ki|ku", "听见海浪的声音"),
            line(4, 8_390, 10_850, "朝まで歩こう", "asa|ma|de|aru|ko|u", "一起走到天亮"),
        ))
        val poems = PoetryCatalog.load()
        val firstPoem = poems.first()
        val secondPoem = poems[1]
        val instrumental = track("instrumental", "月夜", "纯音乐示例", earthset, LyricDocument.EMPTY)
        if (selected.isEmpty() || "hero" in selected) capture(root, "hero", 10, CaptureState(moon, 1_800, false)) { ms ->
            CaptureState(moon, 1_800 + (ms - 700).coerceAtLeast(0), ms >= 700)
        }
        if (selected.isEmpty() || "voices" in selected) capture(root, "voices", 9, CaptureState(echo, 480)) { ms -> CaptureState(echo, 480 + ms) }
        if (selected.isEmpty() || "annotations" in selected) capture(root, "annotations", 9, CaptureState(japanese, 900)) { ms ->
            CaptureState(japanese, 900 + ms, translation = ms !in 4_400..6_299)
        }
        if (selected.isEmpty() || "portrait" in selected) capture(root, "portrait", 8, CaptureState(moon, 2_100),
            width = 540, height = 840) { ms -> CaptureState(moon, 2_100 + ms) }
        val updated = moon.copy(trackKey = "new-moon|website", title = "潮声应答", artist = "多声部示例",
            artwork = reef.artwork, backgroundArtwork = reef.backgroundArtwork, palette = reef.palette,
            lyricColor = reef.lyric, lyricGlowColor = reef.glow, document = echo.document)
        val mix = PlayerMix(1, moon.trackKey, "new-moon", MixArtwork(moon.artwork, moon.lyricColor), 3_200,
            MixArtwork(updated.artwork, updated.lyricColor))
        for ((clip, immersive) in listOf("immersive" to true, "standard" to false)) {
            if (selected.isNotEmpty() && clip !in selected) continue
            capture(root, clip, 9, CaptureState(moon, 2_000), immersive = immersive) { ms ->
                when {
                    ms < 1_350 -> CaptureState(moon, 2_000 + ms)
                    ms < 3_400 -> CaptureState(moon, 2_000 + ms, mix = mix)
                    ms < 5_350 -> CaptureState(updated, ms - 3_100, generation = 1, mix = mix.copy(phase = MixPhase.Handoff))
                    else -> CaptureState(updated, ms - 3_100, generation = 1, mix = mix.copy(phase = MixPhase.Finished))
                }
            }
        }
        if (selected.isEmpty() || "poetry" in selected) capture(root, "poetry", 7, CaptureState(instrumental.copy(poem = firstPoem), 900), immersive = true) { ms ->
            CaptureState(instrumental.copy(poem = if (ms < 3_450) firstPoem else secondPoem), 900 + ms)
        }
    }
}
