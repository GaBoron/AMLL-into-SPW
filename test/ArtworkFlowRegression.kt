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
import io.github.gaboron.amllspw.ui.PlayerSpectrumMotion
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
    verifyBassDisturbance(cover)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyMouseDisturbance(cover: LyricsPresentation) {
    data class FlowFrame(val head: List<Int>, val trail: List<Int>, val offPath: List<Int>,
        val tipProfile: List<Int>, val wakeProfile: List<Int>)

    fun render(options: RenderOptions, move: Boolean): List<FlowFrame> {
        val scene = ImageComposeScene(width = 480, height = 320) {
            PlayerPage(cover, options, Modifier, onPlayback = { PlaybackClock.Sample(0, true, 0, null) },
                onSeek = {}, onTransport = {}, lyrics = {})
        }
        try {
            fun sample(ms: Long) = scene.render(ms * 1_000_000L).use { image ->
                Bitmap.makeFromImage(image).use { bitmap ->
                    fun strip(columns: IntProgression, rows: IntProgression) = columns.flatMap { x ->
                        rows.map { y -> bitmap.getColor(x, y) }
                    }
                    FlowFrame(strip(350..410 step 4, 42..90 step 4), strip(272..310 step 4, 42..90 step 4),
                        strip(300..410 step 4, 125..150 step 4), strip(373..373 step 1, 28..102 step 2),
                        strip(307..307 step 1, 28..102 step 2))
                }
            }
            scene.render(0L).close()
            scene.render(16_000_000L).close()
            if (move) {
                scene.sendPointerEvent(PointerEventType.Enter, Offset(286f, 65f))
                for (x in 286..374 step 22) scene.sendPointerEvent(PointerEventType.Move, Offset(x.toFloat(), 65f))
            }
            return listOf(sample(32), sample(380), sample(1150), sample(2400))
        } finally {
            scene.close()
        }
    }

    val enabled = RenderOptions(enhancedFlow = true, flowMouseDisturbance = true)
    val (undisturbed, slowBackground, lateBackground, normalFlow) = render(enabled, move = false)
    val (disturbed, diffusion, fading, settled) = render(enabled, move = true)
    check(disturbed.head != undisturbed.head && disturbed.trail != undisturbed.trail &&
        disturbed.offPath == undisturbed.offPath) {
        "Mouse movement should leave a ribbon along its previous positions and spare the background off the path"
    }
    fun changed(before: List<Int>, after: List<Int>) = before.indices.count { i ->
        (0..16 step 8).any { shift -> abs(component(before[i], shift) - component(after[i], shift)) >= 2 }
    }
    check(changed(undisturbed.wakeProfile, disturbed.wakeProfile) >
        changed(undisturbed.tipProfile, disturbed.tipProfile) + 2) { "The wake was no wider than the mouse tip" }
    fun chroma(color: Int): Int {
        val channels = (0..16 step 8).map { component(color, it) }
        return channels.max() - channels.min()
    }
    check((undisturbed.head + undisturbed.trail).zip(disturbed.head + disturbed.trail).any { (before, after) ->
        chroma(after) < chroma(before) - 6 || inkLuminance(after) > inkLuminance(before) + .008
    }) {
        "The wake did not reveal a paler cover color"
    }
    val afterStop = changed(slowBackground.trail, diffusion.trail)
    val later = changed(lateBackground.trail, fading.trail)
    check(afterStop > 0 && later < afterStop) { "The mouse wake should remain after stopping and fade progressively" }
    check(settled == normalFlow) { "The background should return to its normal flow after the mouse stops" }

    for (disabled in listOf(enabled.copy(flowMouseDisturbance = false), enabled.copy(enhancedFlow = false),
        enabled.copy(reducedMotion = true))) {
        check(render(disabled, move = true) == render(disabled, move = false)) {
            "Mouse movement changed the background while disturbance was disabled"
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyBassDisturbance(cover: LyricsPresentation) {
    val spectrum = PlayerSpectrumMotion()
    val kick = spectrumTone(62.0, .07f)
    repeat(4) {
        spectrum.accept(kick, detectBass = true)
        spectrum.advance(1f / 60f)
    }
    fun render(bass: PlayerSpectrumMotion?): List<Int> {
        val scene = ImageComposeScene(width = 224, height = 144) {
            PlayerBackground(cover, reducedMotion = false, enhancedFlow = true, bassSpectrum = bass) {
                PlaybackClock.Sample(0, true, 0, null)
            }
        }
        try {
            return scene.render(0).use { image ->
                Bitmap.makeFromImage(image).use { bitmap ->
                    (4 until bitmap.height step 4).flatMap { y ->
                        (4 until bitmap.width step 4).map { x -> bitmap.getColor(x, y) }
                    }
                }
            }
        } finally {
            scene.close()
        }
    }
    val quiet = render(null)
    check(render(spectrum) != quiet) { "A low-frequency attack didn't reach the rendered color layers" }
    repeat(100) {
        spectrum.accept(null, detectBass = true)
        spectrum.advance(1f / 60f)
    }
    check(render(spectrum) == quiet) { "The rendered color layers did not return to their original size" }
}
