package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toComposeImageBitmap
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.LyricsScene
import io.github.gaboron.amllspw.ui.MixArtwork
import io.github.gaboron.amllspw.ui.MixPhase
import io.github.gaboron.amllspw.ui.PlayerArtwork
import io.github.gaboron.amllspw.ui.PlayerMix
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.immersiveMixWeight
import org.jetbrains.skia.Bitmap
import java.awt.image.BufferedImage

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifyPlayerMix() {
    val red = 0xffc43336.toInt()
    val blue = 0xff2369bb.toInt()
    fun cover(color: Int) = BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB).apply {
        setRGB(0, 0, width, height, IntArray(width * height) { color }, 0, width)
    }.toComposeImageBitmap()
    val outgoing = cover(red)
    val incoming = cover(blue)
    val presentation = mutableStateOf(LyricsPresentation(trackKey = "A", artwork = outgoing))
    val state = mutableStateOf(PlayerMix(1, "A", "B", MixArtwork(outgoing, red), 4_000))
    val scene = ImageComposeScene(width = 180, height = 180) {
        PlayerArtwork(presentation.value, Modifier.fillMaxSize(), 180f, 180f,
            { PlaybackClock.Sample(0L, true, 0L, 1f) }, false, 1, "歌词", {}, state.value)
    }
    try {
        fun frame(ms: Long, vararg xs: Int): List<Int> = scene.render(ms * 1_000_000).use { image ->
            Bitmap.makeFromImage(image).use { bitmap -> xs.map { x -> bitmap.getColor(x, 90) } }
        }
        check(frame(0, 20, 155) == listOf(red, red)) { "Artwork flashed before the incoming cover was ready" }
        state.value = state.value.copy(incomingArtwork = MixArtwork(incoming, blue))
        frame(16)
        frame(32)
        check(frame(410, 20, 165) == listOf(red, blue)) { "Both covers should be visible during the mix" }
        check(frame(1_700, 20, 165) == listOf(red, blue)) { "The preview did not wait for handoff" }
        presentation.value = presentation.value.copy(trackKey = "B", artwork = incoming)
        state.value = state.value.copy(phase = MixPhase.Handoff)
        frame(1_716)
        frame(1_732)
        frame(1_950)
        frame(1_966)
        check(frame(2_600, 12, 90) == listOf(red, blue)) { "The outgoing cover left before the mix finished" }
        state.value = state.value.copy(phase = MixPhase.Finished)
        check(frame(2_616, 12, 90) == listOf(red, blue)) { "Finishing jumped away from the displayed frame" }
        frame(2_632)
        check(frame(2_940, 12, 90, 165) == listOf(blue, blue, blue)) { "Incoming cover did not reach its final position" }
    } finally {
        scene.close()
    }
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
    println("Player mix: two visible covers, continuous finish, lyric loading hold and incoming playback position passed")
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
