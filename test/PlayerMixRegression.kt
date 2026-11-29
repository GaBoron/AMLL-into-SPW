package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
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
import io.github.gaboron.amllspw.ui.immersiveMixWeight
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
        val wideEdges = frame(410, 8, 138, 157, 243)
        check(sameColors(wideEdges, leftEdge, rightEdge, leftEdge, rightEdge)) {
            "One of the two cover images lost its edges during the preview (${wideEdges.map { it.toUInt().toString(16) }})"
        }
        overflow.floatValue = 0f
        val narrowEdges = frame(1_700, 5, 100, 114, 175)
        check(sameColors(narrowEdges, leftEdge, rightEdge, leftEdge, rightEdge)) {
            "Both full covers should fit a narrow layout (${narrowEdges.map { it.toUInt().toString(16) }})"
        }
        overflow.floatValue = 70f
        presentation.value = presentation.value.copy(trackKey = "B", artwork = incoming)
        state.value = state.value.copy(phase = MixPhase.Handoff)
        for (ms in listOf(1_716L, 1_732L, 1_950L, 1_966L, 2_600L)) {
            check(frame(ms, 8, 138, 157, 243) == wideEdges) { "The covers moved at the track handoff ($ms ms)" }
        }
        state.value = state.value.copy(phase = MixPhase.Finished)
        check(frame(2_616, 8, 138, 157, 243) == wideEdges) { "Finishing jumped away from the displayed frame" }
        frame(2_632)
        val returning = frame(2_750, 125, 186)
        check(sameColors(returning, blue, blue) || sameColors(returning, blue, rightEdge)) {
            "The new cover did not pass through an intermediate position (${returning.map { it.toUInt().toString(16) }})"
        }
        check(frame(3_400, 8, 90, 171) == listOf(leftEdge, blue, rightEdge)) {
            "Incoming cover did not reach its final position"
        }
    } finally {
        scene.close()
    }
    verifyMixSleevePath()
    check(immersiveMixWeight(0f) == 0f && immersiveMixWeight(1f) == 1f)
    check(immersiveMixWeight(.2f) in .10f..0.15f && immersiveMixWeight(.56f) in .60f..0.70f)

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

private fun verifyMixSleevePath() {
    val delta = .0001f
    for (overflow in listOf(0f, 70f)) {
        fun geometry(progress: Float) = mixingSleeves(180f, overflow, progress).let { sleeves ->
            listOf(sleeves.outgoing, sleeves.outgoing + sleeves.gap, sleeves.incoming)
        }
        val preview = geometry(MIX_SLEEVE_PREVIEW)
        for (nearby in listOf(geometry(MIX_SLEEVE_PREVIEW - delta), geometry(MIX_SLEEVE_PREVIEW + delta))) {
            check(nearby.zip(preview).all { (sample, rest) -> abs(sample - rest) / delta < 1f }) {
                "Cover position or scale has a sharp tangent at the preview"
            }
        }
        check((0..100).all { step ->
            val (outgoing, incomingLeft, incoming) = geometry(step / 100f)
            outgoing in 0f..180f && incoming in 0f..180f && incomingLeft + incoming <= 180f + overflow + .001f
        }) { "The spring path leaves the available cover area" }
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
