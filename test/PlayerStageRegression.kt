package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.image.BufferedImage
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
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
    verifyPrismCover()
    verifyVectorStage()
    verifyCollectionQueue()
    val ordinary = RenderOptions(immersiveCover = true, reducedMotion = true)
    check(ordinary.withStage(PlayerStage.fromPreference("unknown")) === ordinary)
    val song = LyricsPresentation(trackKey = "no-artwork", title = "Test", durationMs = 60000L)
    val expanded = mutableStateOf(true)
    val motion = mutableStateOf(false)
    val minimal = mutableStateOf(false)
    val selection = mutableStateOf(PlayerStage.VINYL)
    val hidden = mutableStateOf(false)
    var seek = -1L
    var volume = .5f
    val scene = ImageComposeScene(width = 840, height = 530, coroutineContext = coroutineContext) {
        val options = ordinary.copy(immersivePlayer = minimal.value, reducedMotion = !motion.value).withStage(selection.value)
        PlayerPage(song, options, Modifier, pageExpanded = expanded.value, lyricsHidden = hidden,
            onExitImmersive = { minimal.value = false },
            readVolume = { volume }, onVolume = { volume = it },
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
            if (style in setOf(PlayerStage.NEON, PlayerStage.PRISM, PlayerStage.VECTOR, PlayerStage.COLLECTION, PlayerStage.PEACH)) {
                check(rail.height == progress.height)
                click(Offset(rail.left + rail.width * .25f, rail.center.y))
                check(abs(volume - .25f) < .01f)
            } else check(rail.height > progress.height)
            check(!jacket.overlaps(lyrics) && !progress.overlaps(lyrics) && !jacket.overlaps(progress))
            when (style) {
                PlayerStage.TAPE, PlayerStage.COMIC -> check(jacket.left > lyrics.right)
                PlayerStage.COLLECTION -> {
                    check(jacket.left >= lyrics.right && jacket.right == 840f)
                    check(progress.top > lyrics.bottom && rail.right < progress.left)
                }
                PlayerStage.VECTOR -> {
                    check(jacket.left > lyrics.right && jacket.width > jacket.height * 1.6f)
                    check(progress.top > jacket.bottom && rail.right < progress.left)
                    check(bounds("更多").bottom < lyrics.top)
                }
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
            check(hidden.value)
            if (style == PlayerStage.PEACH) {
                check(abs(jacket.center.x - 96f) < 2f && abs(jacket.center.y - 373f) < 2f)
                check(bounds("歌曲封面") == jacket && bounds("播放进度") == progress)
            } else if (style == PlayerStage.COLLECTION) check(bounds("歌曲封面") == jacket)
            else check(abs(bounds("歌曲封面").center.x - 420f) <= 1f)
            if (style == PlayerStage.SUNLIT) {
                check(bounds("播放进度") == progress && bounds("音量") == rail)
                check(bounds("歌曲封面").bottom < bounds("更多").top)
            }
            click(bounds("歌曲封面").center)
            check(!hidden.value && bounds("歌曲封面") == jacket)
        }
        minimal.value = true
        repeat(3) { draw() }
        val cover = bounds("歌曲封面")
        check(abs(cover.center.y - 265f) <= 1f && cover.right < bounds("lyrics").left)
        check(scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false).none { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any {
                it in listOf("更多", "播放进度", "音量", "播放")
            } == true
        })
        fun tap(point: Offset, at: Long) {
            scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Touch, timeMillis = at)
            scene.sendPointerEvent(PointerEventType.Release, point, type = PointerType.Touch, timeMillis = at + 20)
        }
        tap(cover.center, 1000)
        delay(500)
        repeat(3) { draw() }
        check(hidden.value && minimal.value)
        val center = bounds("歌曲封面").center
        check(abs(center.x - 420f) <= 1f)
        repeat(2) { tap(center, 2000L + it * 100) }
        repeat(3) { draw() }
        check(!minimal.value && hidden.value)
        check(bounds("更多").width > 0f)
        fun hintVisible() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false).any {
            it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text.contains("双击封面") } == true
        }
        selection.value = PlayerStage.DEFAULT
        hidden.value = false
        minimal.value = true
        for (open in listOf(true, false, true)) {
            expanded.value = open
            repeat(4) {
                draw()
                kotlinx.coroutines.yield()
            }
            check(hintVisible() == open)
        }
        val point = bounds("隐藏歌词").center
        repeat(2) {
            val at = 3000L + it * 100
            scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Mouse, timeMillis = at,
                buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, point, type = PointerType.Mouse, timeMillis = at + 20,
                buttons = PointerButtons(), button = PointerButton.Primary)
        }
        repeat(3) { draw() }
        check(!minimal.value && !hidden.value && !hintVisible())
        motion.value = true
        repeat(4) { draw() }
        fun width() = bounds("隐藏歌词").width
        val initial = width()
        fun transition(enabled: Boolean, frames: Int): List<Float> {
            minimal.value = enabled
            return List(frames) {
                draw()
                width()
            }
        }
        val enter = transition(true, 16)
        val exit = transition(false, 16)
        check(enter.last() > initial + 5f && abs(exit.last() - initial) < 1f)
        check(enter.distinct().size >= 6 && exit.distinct().size >= 6)
        check(enter.zipWithNext().all { (a, b) -> b >= a })
        check(exit.zipWithNext().all { (a, b) -> b <= a })
        val partial = transition(true, 6).last()
        val reverse = transition(false, 16)
        check(partial > initial && partial < enter.last())
        // The frame that applies the new target can still advance the previous tween by one tick.
        check(reverse.first() in (partial - 1f)..(enter[6] + 1f)) { "enter=$enter reverse=$reverse" }
        check(reverse.max() < enter.last() && abs(reverse.last() - initial) < 1f) { "reverse=$reverse" }
        check(ordinary.immersiveCover && !ordinary.rebuildPlayerPage)
    } finally {
        scene.close()
    }
    println("Player stages: missing art, layouts, seeking and lyric toggles passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private suspend fun verifyCollectionQueue() {
    val rows = List(40) { PlayerQueueEntry("id-$it", "Song $it", "Artist") }
    val queue = PlayerQueue(rows, rows.reversed(), "id-15", true)
    var selected = ""
    val scene = ImageComposeScene(width = 1440, height = 810, coroutineContext = coroutineContext) {
        val song = LyricsPresentation(trackKey = "15", title = "Current")
        PlayerPage(song, RenderOptions().withStage(PlayerStage.COLLECTION), Modifier,
            onPlayback = { PlaybackClock.Sample(0, false, 0, 1f) }, onSeek = {}, onTransport = {},
            collectionQueue = { content -> content(queue, true) { selected = it } }) {}
    }
    try {
        repeat(3) { scene.render(it * 40_000_000L).close() }
        fun songBounds(index: Int) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            .single { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "Song $index" }
            .boundsInWindow
        val target = songBounds(5)
        check(target.left > songBounds(15).right)
        scene.sendPointerEvent(PointerEventType.Press, target.center, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Release, target.center, type = PointerType.Touch)
        scene.render(160_000_000L).close()
        check(selected == "id-5")
    } finally {
        scene.close()
    }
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

@OptIn(ExperimentalComposeUiApi::class)
private suspend fun verifyVectorStage() {
    val art = BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB).apply {
        for (x in 0 until width) for (y in 0 until height) setRGB(x, y, 0xdf1524)
    }.toComposeImageBitmap()
    val song = LyricsPresentation(trackKey = "vector", artwork = art)
    val motion = PlayerSpectrumMotion()
    val slot = VectorLayout(AmllPlayerStyle(960f, 540f), 1f).cover
    val scene = ImageComposeScene(width = 960, height = 540, coroutineContext = coroutineContext) {
        StageArtwork(PlayerStage.VECTOR, song,
            Modifier.offset(slot.left.dp, slot.top.dp).size(slot.width.dp, slot.height.dp),
            { PlaybackClock.Sample(0, false, 0, 1f) }, reducedMotion = false, expanded = false,
            video = null, pending = false, spectrum = motion, toggleLabel = "隐藏歌词", onToggle = {})
    }
    fun sample(frame: Int) = scene.render(frame * 16_000_000L).use { image ->
        Bitmap.makeFromImage(image).use { pixels ->
            fun red(x: Float, y: Float) = pixels.getColor(
                (slot.left + x * slot.width).toInt(), (slot.top + y * slot.height).toInt()
            ) shr 16 and 255
            check(red(.1f, .1f) < 140 && red(.9f, .9f) < 140)
            check(red(.1f, .9f) > 160 && red(.9f, .1f) > 160)
            IntArray(360) { x -> pixels.getColor(x, 534) }
        }
    }
    try {
        val quiet = sample(0)
        val tone = spectrumTone(120.0, .06f)
        repeat(12) {
            motion.accept(tone)
            motion.advance(1f / 60f)
        }
        val peak = sample(1)
        check(!peak.contentEquals(quiet))
        check(sample(2).contentEquals(peak))
    } finally {
        scene.close()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private suspend fun verifyPrismCover() {
    val art = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB).apply {
        for (x in 0 until width) for (y in 0 until height) setRGB(x, y, 0xc42337)
    }.toComposeImageBitmap()
    val song = LyricsPresentation(trackKey = "prism", artwork = art)
    val motion = PlayerSpectrumMotion()
    val scene = ImageComposeScene(width = 500, height = 500, coroutineContext = coroutineContext) {
        StageArtwork(PlayerStage.PRISM, song, Modifier.fillMaxSize(),
            { PlaybackClock.Sample(12000, false, 0, 1f) }, reducedMotion = false, expanded = false,
            video = null, pending = false, spectrum = motion, toggleLabel = "隐藏歌词", onToggle = {})
    }
    fun sample(frame: Long) = scene.render(frame * 16_000_000L).use { image ->
        Bitmap.makeFromImage(image).use { pixels ->
            // The red jacket should reach the inner rim. A strong tone must cross it
            // and paint cyan inside the disc without changing the artwork at its center.
            check(pixels.getColor(250, 250) and 255 < 80)
            List(360) { degree ->
                val angle = degree * PI / 180
                fun blue(radius: Int) = pixels.getColor((250 + radius * cos(angle)).toInt(),
                    (250 + radius * sin(angle)).toInt()) and 255
                if (frame == 0L) {
                    check(blue(180) < 100 && blue(191) > 130)
                }
                blue(168)
            }
        }
    }
    try {
        val quiet = sample(0)
        val tone = spectrumTone(120.0, .06f)
        repeat(12) {
            motion.accept(tone)
            motion.advance(1f / 60f)
        }
        val peak = sample(1)
        check(peak.indices.count { peak[it] > quiet[it] + 75 } >= 2)
        check(sample(2) == peak)
    } finally {
        scene.close()
    }
}
