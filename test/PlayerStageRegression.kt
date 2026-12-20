package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifyPlayerStages() = runBlocking {
    verifyDialogueLayout()
    verifySunlitPressing()
    val ordinary = RenderOptions(immersiveCover = true, reducedMotion = true)
    check(ordinary.withStage(PlayerStage.fromPreference("unknown")) === ordinary)
    val song = LyricsPresentation(trackKey = "no-artwork", title = "Test", durationMs = 60000L)
    val selection = mutableStateOf(PlayerStage.VINYL)
    val hidden = mutableStateOf(false)
    var seek = -1L
    var volume = .5f
    val scene = ImageComposeScene(width = 840, height = 530, coroutineContext = coroutineContext) {
        val options = ordinary.withStage(selection.value)
        PlayerPage(song, options, Modifier, lyricsHidden = hidden, readVolume = { volume }, onVolume = { volume = it },
            onPlayback = { PlaybackClock.Sample(12000, false, 0, 1f) }, onSeek = { seek = it }, onTransport = {}) {
            Box(Modifier.fillMaxSize().semantics { contentDescription = "lyrics" })
        }
    }
    var time = 0L
    fun draw() {
        scene.render(time).close()
        time += 40_000_000
    }
    fun bounds(label: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        .single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }.boundsInWindow
    fun click(point: Offset) {
        scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Release, point, type = PointerType.Touch)
        repeat(3) { draw() }
    }
    try {
        for (style in PlayerStage.entries.filterNot { it == PlayerStage.DEFAULT }) {
            val options = ordinary.withStage(PlayerStage.fromPreference(style.key))
            check(options.stage == style && options.rebuildPlayerPage && !options.immersiveCover)
            check(options.forSession(OriginalSettings()).stage == PlayerStage.DEFAULT)
            check(options.forSession(null) === options)
            selection.value = style
            repeat(3) { draw() }
            val jacket = bounds("歌曲封面")
            val lyrics = bounds("lyrics")
            val progress = bounds("播放进度")
            val rail = bounds("音量")
            if (style == PlayerStage.NEON) {
                check(rail.height == progress.height)
                click(Offset(rail.left + rail.width * .25f, rail.center.y))
                check(abs(volume - .25f) < .01f)
            } else check(rail.height > progress.height)
            check(!jacket.overlaps(lyrics) && !progress.overlaps(lyrics) && !jacket.overlaps(progress))
            when (style) {
                PlayerStage.TAPE, PlayerStage.COMIC -> check(jacket.left > lyrics.right)
                PlayerStage.SUNLIT -> {
                    val title = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                        .single { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == song.title }
                        .boundsInWindow
                    check(title.bottom <= lyrics.top && title.left in lyrics.left..lyrics.center.x)
                    check(jacket.left > lyrics.right && jacket.right == 840f && jacket.top == 0f)
                    check(jacket.height > 530f * .6f && jacket.width > 840f * .33f)
                    check(progress.top > lyrics.bottom && rail.right < progress.left)
                }
                PlayerStage.POSTER, PlayerStage.HARBOR -> check(progress.top > lyrics.bottom && jacket.top > lyrics.bottom)
                else -> check(jacket.right < lyrics.left)
            }
            seek = -1
            click(Offset(progress.left + progress.width * .75f, progress.center.y))
            check(abs(seek - 45000) < 500) { "Seek failed for $style at $seek" }
            click(jacket.center)
            check(hidden.value && abs(bounds("歌曲封面").center.x - 420f) <= 1f)
            if (style == PlayerStage.SUNLIT) {
                check(bounds("播放进度") == progress && bounds("音量") == rail)
                check(bounds("歌曲封面").bottom < bounds("更多").top)
            }
            click(bounds("歌曲封面").center)
            check(!hidden.value && bounds("歌曲封面") == jacket)
        }
        check(ordinary.immersiveCover && !ordinary.rebuildPlayerPage)
    } finally {
        scene.close()
    }
    println("Player stages: missing art, layouts, seeking and lyric toggles passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private suspend fun verifySunlitPressing() {
    val position = mutableLongStateOf(0L)
    val scene = ImageComposeScene(width = 320, height = 320, coroutineContext = coroutineContext) {
        Box(Modifier.fillMaxSize().sunlitRecord { position.longValue })
    }
    var time = 0L
    // Sample only the grooves, away from the rotating cover. The loading fallback is radial.
    fun ring(ms: Long): List<Int> {
        position.longValue = ms
        time += 16_000_000L
        return scene.render(time).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                List(48) { i ->
                    val angle = i * PI / 24
                    pixels.getColor((160 + 128 * cos(angle)).toInt(), (160 + 128 * sin(angle)).toInt()) and 255
                }
            }
        }
    }
    try {
        val start = withTimeout(5_000L) {
            var samples = ring(0)
            while (samples.max() - samples.min() < 40) {
                delay(10)
                samples = ring(0)
            }
            samples
        }
        val quarter = ring(7_500)
        check(start.indices.count { abs(start[it] - quarter[it]) > 4 } > 8) { "Vinyl pigment did not rotate" }
        check(ring(7_500) == quarter && ring(30_000) == start) { "Vinyl drifted at rest or after one turn" }
    } finally {
        scene.close()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyDialogueLayout() {
    val scene = ImageComposeScene(width = 360, height = 420) {
        val measurer = rememberTextMeasurer()
        fun sides(dialogue: Boolean, duet: Boolean = false): List<Boolean> {
            val lines = listOf(0, 0, 1, 2).mapIndexed { index, group ->
                val start = group * 1000L
                LyricLine(start, start + 1000, listOf(LyricWord("A", start, start + 1000, ruby = "a")),
                    translation = "First", group = group, duet = duet && group == 2, background = index == 1)
            }
            val document = LyricDocument(lines, LyricDocument.Origin.TTML)
            val layouts = layoutLyrics(document, measurer, 360, 28f, true, true, true,
                dialogue = dialogue).flatMap { it.rows }
            return layouts.map { row ->
                check(row.line === lines[row.documentIndex] && row.rubyRuns.isNotEmpty())
                check(row.auxiliary.single().layout.layoutInput.style.textAlign == row.main.layoutInput.style.textAlign)
                row.alignRight
            }
        }
        check(sides(false).none { it })
        check(sides(true) == listOf(false, false, true, false))
        check(sides(true, duet = true) == listOf(false, false, false, true))
    }
    try {
        scene.render(0L).close()
    } finally {
        scene.close()
    }
}
