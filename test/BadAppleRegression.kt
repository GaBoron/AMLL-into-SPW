package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifyBadApple() = runBlocking {
    val ordinary = RenderOptions(coloredLyrics = true, rainbowLyrics = true, brightHdrLyrics = true,
        reducedMotion = true, hideFooter = true, typography = LyricTypography(fontSizeSp = 28))
    check(ordinary.withBadApple(false) === ordinary && !ordinary.badApple)
    val binary = ordinary.withBadApple(true)
    val original = binary.forSession(OriginalSettings(background = OriginalBackground.SOLID))
    for (page in listOf(binary, original)) {
        check(page.badApple && page.rebuildPlayerPage && !page.usesColoredInk && !page.requestsHdr)
    }
    check(!ordinary.rebuildPlayerPage && ordinary.rainbowLyrics && ordinary.requestsHdr)

    // Two saturated colors sit on opposite sides of the luminance threshold.
    val red = 0xffff0000.toInt()
    val green = 0xff00ff00.toInt()
    val cover = Surface.makeRasterN32Premul(32, 32).use { surface ->
        surface.canvas.clear(red)
        Paint().use { paint ->
            paint.color = green
            surface.canvas.drawRect(Rect.makeXYWH(16f, 0f, 16f, 32f), paint)
        }
        surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
    }
    val line = LyricLine(0, 8000, listOf(LyricWord("One ", 0, 4000), LyricWord("Two", 4000, 8000)),
        translation = "Translation")
    val song = LyricsPresentation(trackKey = "binary", title = "Night", artist = "Day", artwork = cover,
        durationMs = 8000, document = LyricDocument(listOf(line), LyricDocument.Origin.TTML))
    val current = mutableStateOf(song)
    val options = mutableStateOf(binary)
    val hidden = mutableStateOf(false)
    val scene = ImageComposeScene(width = 680, height = 440, coroutineContext = coroutineContext) {
        val page = options.value
        PlayerPage(current.value, page, Modifier, lyricsHidden = hidden,
            onPlayback = { PlaybackClock.Sample(2000, true, 0, 1f) }, onSeek = {}, onTransport = {},
            readVolume = { .6f }) {
            val framing = LocalPlayerLyricFraming.current
            NativeLyricsSurface(current.value, page, Modifier.fillMaxSize(), { 2000L }, {}, true,
                foregroundColor = framing.color, adaptiveInk = framing.adaptiveInk)
        }
    }
    val black = 0xff000000.toInt()
    val white = 0xffffffff.toInt()
    var time = 0L
    fun frame() = scene.render(time.also { time += 50_000_000L }).use { Bitmap.makeFromImage(it) }
    fun Bitmap.checkBinary() {
        for (y in 0 until height) for (x in 0 until width) {
            val pixel = getColor(x, y)
            check(pixel == black || pixel == white) { "Unexpected ARGB ${pixel.toUInt().toString(16)} at $x,$y" }
        }
    }
    fun bounds(label: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        .first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }.boundsInWindow
    try {
        for (background in listOf(black, white)) {
            current.value = song.copy(palette = List(4) { background })
            val deadline = System.nanoTime() + 5_000_000_000L
            while (true) {
                val ready = frame().use { pixels ->
                    if (pixels.getColor(0, 0) != background) return@use false
                    // No artwork or controls in the right column. A blank page must fail.
                    val ink = (60 until 380).sumOf { y ->
                        (350 until 660).count { x -> pixels.getColor(x, y) != background }
                    }
                    if (ink < 200) return@use false
                    pixels.checkBinary()
                    val coverBounds = bounds("歌曲封面")
                    val middle = coverBounds.center.y.toInt()
                    check(pixels.getColor((coverBounds.left + coverBounds.width * .25f).toInt(), middle) == black)
                    check(pixels.getColor((coverBounds.left + coverBounds.width * .75f).toInt(), middle) == white)
                    val rail = bounds("播放进度")
                    fun railColor(fraction: Float) =
                        pixels.getColor((rail.left + rail.width * fraction).toInt(), rail.center.y.toInt())
                    check(railColor(.1f) != background && railColor(.7f) == background)
                    true
                }
                if (ready) break
                check(System.nanoTime() < deadline) { "Missing contrasting lyrics on background $background" }
                delay(5)
            }
        }
        for (stage in PlayerStage.entries.filterNot { it == PlayerStage.DEFAULT }) {
            options.value = ordinary.withStage(stage).withBadApple(true)
            frame().use { it.checkBinary() }
        }
        options.value = ordinary
        frame().use { pixels ->
            val art = bounds("歌曲封面")
            check(pixels.getColor((art.left + art.width * .25f).toInt(), art.center.y.toInt()) == red)
        }
        options.value = binary.copy(reducedMotion = false)
        frame().use { it.checkBinary() }
        hidden.value = true
        repeat(6) { frame().use { it.checkBinary() } }
        hidden.value = false
        options.value = original
        repeat(3) { frame().use { it.checkBinary() } }
    } finally {
        scene.close()
    }
    println("Bad Apple: binary frames, contrast on both backgrounds, controls and color restoration passed")
}
