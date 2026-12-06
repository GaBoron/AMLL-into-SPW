package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.LyricsScene
import io.github.gaboron.amllspw.ui.MIX_SLEEVE_PREVIEW
import io.github.gaboron.amllspw.ui.MixArtwork
import io.github.gaboron.amllspw.ui.MixPhase
import io.github.gaboron.amllspw.ui.PlayerArtwork
import io.github.gaboron.amllspw.ui.PlayerMix
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.mixingSleeves
import org.jetbrains.skia.Bitmap
import java.awt.image.BufferedImage
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifyPlayerMix() {
    val red = 0xffc43336.toInt()
    val blue = 0xff2369bb.toInt()
    val leftEdge = 0xfff4a032.toInt()
    val rightEdge = 0xff52dc7f.toInt()
    fun cover(color: Int) = BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB).apply {
        val pixels = IntArray(width * height) { i ->
            when (i % width) {
                in 0..3 -> leftEdge
                in 44..47 -> rightEdge
                else -> color
            }
        }
        setRGB(0, 0, width, height, pixels, 0, width)
    }.toComposeImageBitmap()
    val outgoing = cover(red)
    val incoming = cover(blue)
    val presentation = mutableStateOf(LyricsPresentation(trackKey = "A", artwork = outgoing))
    val state = mutableStateOf(PlayerMix(1, "A", "B", MixArtwork(outgoing, red), 4_000))
    val overflow = mutableFloatStateOf(70f)
    val scene = ImageComposeScene(width = 260, height = 180) {
        PlayerArtwork(presentation.value, Modifier.size(180.dp), 180f, 180f,
            { PlaybackClock.Sample(0L, false, 0L, 1f) }, false, 1, "歌词", {}, state.value, overflow.floatValue)
    }
    try {
        fun frame(ms: Long, vararg xs: Int): List<Int> = scene.render(ms * 1_000_000).use { image ->
            Bitmap.makeFromImage(image).use { bitmap -> xs.map { x -> bitmap.getColor(x, 90) } }
        }
        fun sameColors(actual: List<Int>, vararg expected: Int) = actual.zip(expected.toList()).all { (a, b) ->
            listOf(0, 8, 16, 24).all { channel -> abs((a ushr channel and 255) - (b ushr channel and 255)) <= 3 }
        }
        check(frame(0, 20, 155, 171) == listOf(red, red, rightEdge)) {
            "The simulated record or paused scale changed the cover during the mix"
        }
        check(frame(1, 212).single().ushr(24) <= 10) { "The simulated record was drawn behind the paused mix" }
        state.value = state.value.copy(incomingArtwork = MixArtwork(incoming, blue))
        frame(16)
        frame(32)
        val wideEdges = frame(650, 8, 124, 142, 221)
        check(sameColors(wideEdges, leftEdge, rightEdge, leftEdge, rightEdge)) {
            "One of the two cover images lost its edges during the preview (${wideEdges.map { it.toUInt().toString(16) }})"
        }
        overflow.floatValue = 0f
        val narrowEdges = frame(1_700, 5, 89, 103, 158)
        check(sameColors(narrowEdges, leftEdge, rightEdge, leftEdge, rightEdge)) {
            "Both full covers should fit a narrow layout (${narrowEdges.map { it.toUInt().toString(16) }})"
        }
        overflow.floatValue = 70f
        presentation.value = presentation.value.copy(trackKey = "B", artwork = incoming)
        state.value = state.value.copy(phase = MixPhase.Handoff)
        for (ms in listOf(1_716L, 1_732L, 1_950L, 1_966L, 2_600L)) {
            check(frame(ms, 8, 124, 142, 221) == wideEdges) { "The covers moved at the track handoff ($ms ms)" }
        }
        state.value = state.value.copy(phase = MixPhase.Finished)
        check(frame(2_616, 8, 124, 142, 221) == wideEdges) { "Finishing jumped away from the displayed frame" }
        frame(2_632)
        check(frame(2_712, 90).single() == red) { "The beginning of the return accelerated too abruptly" }
        val returning = frame(2_840, 125, 183)
        check(sameColors(returning, blue, blue) || sameColors(returning, blue, rightEdge)) {
            "The new cover did not pass through an intermediate position (${returning.map { it.toUInt().toString(16) }})"
        }
        check(frame(3_590, 8, 90, 171) == listOf(leftEdge, blue, rightEdge)) {
            "Incoming cover did not reach its final position"
        }
    } finally {
        scene.close()
    }
    verifyMixSleevePath()
    verifyRectangularSleeves()

    val clock = PlaybackClock { 0L }
    clock.playing("B", true)
    clock.seed("B", 12_300, true)
    check(clock.sample("B").positionMs == 12_300L)
    clock.sync("B", 12_500)
    clock.seed("B", 12_300, true)
    check(clock.sample("B").positionMs == 12_500L)
    verifyMixLyricsHold()
    println("Player mix: complete covers, smooth sleeve path, held overlap, spring return and lyric handoff passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyRectangularSleeves() {
    val start = 0xffcd5724.toInt()
    val end = 0xff379664.toInt()
    val middle = 0xff424e7b.toInt()
    fun cover(portrait: Boolean): ImageBitmap {
        val image = BufferedImage(if (portrait) 60 else 120, if (portrait) 120 else 60, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) for (x in 0 until image.width) {
            image.setRGB(x, y, when (if (portrait) y else x) {
                in 0..23 -> start
                in 96..119 -> end
                else -> middle
            })
        }
        return image.toComposeImageBitmap()
    }
    val portrait = cover(true)
    val landscape = cover(false)
    val presentation = mutableStateOf(LyricsPresentation(trackKey = "portrait", artwork = portrait))
    val mix = mutableStateOf<PlayerMix?>(null)
    val scene = ImageComposeScene(width = 260, height = 180) {
        PlayerArtwork(presentation.value, Modifier.size(180.dp), 180f, 180f,
            { PlaybackClock.Sample(0L, true, 0L, 1f) }, false, 1, "歌词", {}, mix.value, 70f)
    }
    try {
        fun frame(ms: Long, vararg points: Pair<Int, Int>) = scene.render(ms * 1_000_000).use { image ->
            Bitmap.makeFromImage(image).use { bitmap -> points.map { (x, y) -> bitmap.getColor(x, y) } }
        }
        check(frame(0, 90 to 10, 90 to 170, 5 to 90) == listOf(start, end, 0)) {
            "A portrait cover must fill the slot vertically and keep its top and bottom"
        }
        mix.value = PlayerMix(2, "portrait", "landscape", MixArtwork(portrait, null), 4_000,
            MixArtwork(landscape, null))
        frame(16)
        frame(32)
        check(frame(700, 65 to 34, 65 to 146, 147 to 90, 217 to 90) == listOf(start, end, start, end)) {
            "The mix preview cropped an outgoing or incoming cover"
        }
        presentation.value = LyricsPresentation(trackKey = "landscape", artwork = landscape)
        mix.value = mix.value?.copy(phase = MixPhase.Finished)
        frame(716)
        frame(732)
        val settled = listOf(10 to 90, 170 to 90, 90 to 5)
        check(frame(1_700, *settled.toTypedArray()) == listOf(start, end, 0))
        mix.value = null
        check(frame(1_716, *settled.toTypedArray()) == listOf(start, end, 0))
    } finally {
        scene.close()
    }
}

private fun verifyMixSleevePath() {
    val delta = .0001f
    for (overflow in listOf(0f, 70f)) {
        fun geometry(progress: Float) = mixingSleeves(180f, overflow, progress).let { sleeves ->
            listOf(sleeves.outgoing, sleeves.outgoing + sleeves.gap, sleeves.incoming, sleeves.incomingLift)
        }
        val preview = geometry(MIX_SLEEVE_PREVIEW)
        check(preview[1] + preview[2] <= (180f + overflow) * .92f) {
            "The preview should leave breathing room beside the covers"
        }
        for (nearby in listOf(geometry(MIX_SLEEVE_PREVIEW - delta), geometry(MIX_SLEEVE_PREVIEW + delta))) {
            check(nearby.zip(preview).all { (sample, rest) -> abs(sample - rest) / delta < 1f }) {
                "Cover position or scale has a sharp tangent at the preview"
            }
        }
        check((0..100).all { step ->
            val (outgoing, incomingLeft, incoming, lift) = geometry(step / 100f)
            outgoing in 0f..180f && incoming in 0f..180f &&
                incomingLeft + incoming <= 180f + overflow + .001f && lift in 0f..(180f - incoming) / 2f
        }) { "The spring path leaves the available cover area" }
        check(preview.last() == 0f && geometry(1f).last() == 0f &&
            geometry(MIX_SLEEVE_PREVIEW / 2f).last() > 3f && geometry(.60f).last() > 3f) {
            "The incoming cover should lift during both legs and rest level at their endpoints"
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyMixLyricsHold() {
    val initial = LyricsPresentation(trackKey = "A")
    val incoming = LyricsPresentation(trackKey = "B", loading = true)
    val target = mutableStateOf(initial)
    val composed = mutableListOf<LyricsPresentation>()
    val scene = ImageComposeScene(width = 100, height = 100) {
        LyricsScene(target.value, RenderOptions(), Modifier.fillMaxSize(), {}, mixHandoff = target.value.trackKey == "B") {
            SideEffect { composed += it }
        }
    }
    try {
        scene.render(0L).close()
        check(composed.contains(initial))
        target.value = incoming
        scene.render(16_000_000L).close()
        scene.render(32_000_000L).close()
        check(!composed.contains(incoming)) { "Lyrics switched to the loading scene during the mix handoff" }
        val ready = incoming.copy(loading = false)
        target.value = ready
        scene.render(48_000_000L).close()
        scene.render(64_000_000L).close()
        check(composed.contains(ready)) { "Ready lyrics did not enter at handoff" }
    } finally {
        scene.close()
    }
}
