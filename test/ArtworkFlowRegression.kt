package io.github.gaboron.amllspw.verify

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import io.github.gaboron.amllspw.cover.blurredCoverArtwork
import io.github.gaboron.amllspw.cover.component
import io.github.gaboron.amllspw.cover.inkContrast
import io.github.gaboron.amllspw.cover.inkLuminance
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.ArtworkFlowRenderer
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.PlayerBackground
import io.github.gaboron.amllspw.ui.PlayerPage
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.rememberFlowInk
import org.jetbrains.skia.Bitmap
import java.awt.image.BufferedImage
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifyArtworkFlow() {
    // A center crop sees only white. Only full-frame sampling can recover the colored sides.
    val source = BufferedImage(480, 160, BufferedImage.TYPE_INT_RGB).apply {
        setRGB(0, 0, width, height, IntArray(width * height) {
            when (it % width) {
                in 0..153 -> 0xffed2850.toInt()
                in 326..479 -> 0xff2372ec.toInt()
                else -> -1
            }
        }, 0, width)
    }.toComposeImageBitmap()
    val cover = LyricsPresentation(trackKey = "wide cover",
        backgroundArtwork = blurredCoverArtwork(source),
        enhancedBackgroundArtwork = blurredCoverArtwork(source, enhanced = true),
        lyricGlowColor = 0xffed2850.toInt())
    val enhanced = mutableStateOf(false)
    val reducedMotion = mutableStateOf(true)
    var playing = true
    var foreground = -1
    ArtworkFlowRenderer.shader.preload()
    val scene = ImageComposeScene(width = 224, height = 144) {
        foreground = rememberFlowInk(cover, colored = true).primary
        PlayerBackground(cover, reducedMotion.value, enhanced.value) { PlaybackClock.Sample(0, playing, 0, null) }
    }
    try {
        fun sample(ms: Long) = scene.render(ms * 1_000_000L).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                (4 until bitmap.height step 4).flatMap { y ->
                    (4 until bitmap.width step 4).map { x -> bitmap.getColor(x, y) }
                }
            }
        }
        val standard = sample(0)
        check(standard.all { component(it, 0) - component(it, 16) in -3..3 })

        val standardInk = foreground
        enhanced.value = true
        val still = sample(16)
        check(still.any { component(it, 16) - component(it, 8) > 30 } &&
            still.any { component(it, 0) - component(it, 16) > 30 }) {
            "Enhanced flow lost one of the artwork's colored edges"
        }
        check(foreground == standardInk && foreground != -1)
        check((standard + still).all { inkContrast(inkLuminance(foreground), inkLuminance(it)) >= 4.5 }) {
            "One of the flow styles overwhelmed the shared tinted foreground"
        }
        check(sample(1800) == still) { "Reduced motion did not freeze the enhanced colors" }

        reducedMotion.value = false
        sample(1816)
        sample(1832)
        fun colorTravel(a: List<Int>, b: List<Int>) = a.indices.sumOf { i ->
            (0..16 step 8).sumOf { shift -> abs(component(a[i], shift) - component(b[i], shift)) }
        }
        val active = colorTravel(sample(2400), sample(3400))
        playing = false
        for (ms in 3500L..4200L step 100) scene.render(ms * 1_000_000L).close()
        val paused = colorTravel(sample(4300), sample(5300))
        check(paused in 1 until active) {
            "The enhanced background should drift more slowly while paused (paused=$paused, playing=$active)"
        }
    } finally {
        scene.close()
    }
    verifyMouseDisturbance(cover)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyMouseDisturbance(cover: LyricsPresentation) {
    data class FlowFrame(val near: List<Int>, val far: List<Int>)

    fun render(options: RenderOptions, move: Boolean): Pair<FlowFrame, FlowFrame> {
        val scene = ImageComposeScene(width = 480, height = 320) {
            PlayerPage(cover, options, Modifier, onPlayback = { PlaybackClock.Sample(0, true, 0, null) },
                onSeek = {}, onTransport = {}, lyrics = {})
        }
        try {
            fun sample(ms: Long) = scene.render(ms * 1_000_000L).use { image ->
                Bitmap.makeFromImage(image).use { bitmap ->
                    fun strip(columns: IntProgression) = columns.flatMap { x ->
                        (42..90 step 4).map { y -> bitmap.getColor(x, y) }
                    }
                    FlowFrame(strip(306..418 step 4), strip(10..56 step 4))
                }
            }
            scene.render(0L).close()
            scene.render(16_000_000L).close()
            if (move) {
                scene.sendPointerEvent(PointerEventType.Enter, Offset(286f, 65f))
                for (x in 286..374 step 22) scene.sendPointerEvent(PointerEventType.Move, Offset(x.toFloat(), 65f))
            }
            return sample(32) to sample(2400)
        } finally {
            scene.close()
        }
    }

    val enabled = RenderOptions(enhancedFlow = true, flowMouseDisturbance = true)
    val (undisturbed, normalFlow) = render(enabled, move = false)
    val (disturbed, settled) = render(enabled, move = true)
    check(disturbed.near != undisturbed.near && disturbed.far == undisturbed.far) {
        "Mouse movement should bend only the nearby background"
    }
    check(settled == normalFlow) { "The background should return to its normal flow after the mouse stops" }

    for (disabled in listOf(enabled.copy(flowMouseDisturbance = false), enabled.copy(enhancedFlow = false),
        enabled.copy(reducedMotion = true))) {
        check(render(disabled, move = true) == render(disabled, move = false)) {
            "Mouse movement changed the background while disturbance was disabled"
        }
    }
}
