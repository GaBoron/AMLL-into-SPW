package io.github.gaboron.amllspw.verify

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import io.github.gaboron.amllspw.cover.FlowArtwork
import io.github.gaboron.amllspw.cover.component
import io.github.gaboron.amllspw.cover.inkContrast
import io.github.gaboron.amllspw.cover.inkLuminance
import io.github.gaboron.amllspw.host.CoverPaletteReader
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.ArtworkFlowFluid
import io.github.gaboron.amllspw.ui.ArtworkFlowRenderer
import io.github.gaboron.amllspw.ui.FlowCadence
import io.github.gaboron.amllspw.ui.FLOW_FIELD_SIZE
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.PlayerBackground
import io.github.gaboron.amllspw.ui.PlayerPage
import io.github.gaboron.amllspw.ui.PlayerSpectrumMotion
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.rememberFlowInk
import org.jetbrains.skia.Bitmap
import java.awt.image.BufferedImage
import java.util.concurrent.atomic.AtomicInteger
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
        flowArtwork = FlowArtwork(source).apply { prepare(false); prepare(true) },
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
    for (hz in listOf(30, 60, 120, 144, 240)) {
        val cadence = FlowCadence()
        val draws = (0 until hz).count { cadence.due(it * 1_000_000_000L / hz) }
        check(draws == minOf(hz, 60)) { "Unexpected flow cadence at $hz Hz: $draws" }
    }
    verifySharedFlowArtwork()
    verifyMouseDisturbance(cover)
    verifyFluidCarriesColor()
    verifyFluidUsesLocalColors(cover)
    verifyBassDisturbance(cover)
    verifyPortraitSpectrum(cover)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyMouseDisturbance(cover: LyricsPresentation) {
    data class FlowFrame(val current: List<Int>, val far: List<Int>)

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
                    FlowFrame(strip(270..443 step 4, 26..114 step 4), strip(12..86 step 4, 106..148 step 4))
                }
            }
            scene.render(0L).close()
            scene.render(16_000_000L).close()
            if (move) {
                scene.sendPointerEvent(PointerEventType.Enter, Offset(286f, 65f))
                for (x in 286..374 step 22) scene.sendPointerEvent(PointerEventType.Move, Offset(x.toFloat(), 65f))
            }
            return listOf(sample(32), sample(96), sample(2800))
        } finally {
            scene.close()
        }
    }

    val enabled = RenderOptions(enhancedFlow = true, flowMouseDisturbance = true)
    val (undisturbed, flowingBackground, normalFlow) = render(enabled, move = false)
    val (disturbed, afterStop, settled) = render(enabled, move = true)
    check(disturbed.current != undisturbed.current && disturbed.far == undisturbed.far) {
        "Mouse motion should stir the neighboring backdrop and leave distant colors unchanged"
    }
    check(afterStop.current != flowingBackground.current) { "The fluid stopped as soon as mouse input ended" }
    check(settled == normalFlow) { "The background should return to its normal flow after the mouse stops" }

    for (disabled in listOf(enabled.copy(flowMouseDisturbance = false), enabled.copy(enhancedFlow = false),
        enabled.copy(reducedMotion = true))) {
        check(render(disabled, move = true) == render(disabled, move = false)) {
            "Mouse movement changed the background while disturbance was disabled"
        }
    }
}

private fun verifyFluidCarriesColor() {
    val fluid = ArtworkFlowFluid()
    val side = FLOW_FIELD_SIZE
    val dt = 1f / 60f
    for (step in 0 until 8) {
        val x = -.24f + step * .032f
        fluid.move(Offset(x, 0f), Offset(x + .032f, 0f))
        fluid.advance(dt)
    }
    fun coverageAt(cell: Int) = fluid.pixels[cell * 4 + 2].toInt() and 255
    fun dyeCenter(): Double {
        val weight = (0 until side * side).sumOf(::coverageAt)
        check(weight > 0) { "The fluid lost all color while still moving" }
        return (0 until side * side).sumOf { (it % side) * coverageAt(it) }.toDouble() / weight
    }
    fun spreadAcrossStroke(): Double {
        val weight = (0 until side * side).sumOf(::coverageAt)
        check(weight > 0)
        return (0 until side * side).sumOf {
            val distance = it / side + .5 - side / 2.0
            distance * distance * coverageAt(it)
        } / weight
    }
    fun crossFlow(rows: IntRange) = rows.flatMap { row ->
        (0 until side).map { column -> (fluid.pixels[(row * side + column) * 4 + 1].toInt() and 255) - 128 }
    }
    val upper = crossFlow(side / 2 - 6 until side / 2 - 1)
    val lower = crossFlow(side / 2 + 1..side / 2 + 6)
    check((upper.max() > 3 && lower.min() < -3) || (upper.min() < -3 && lower.max() > 3)) {
        "The flow did not curve onto both sides of a horizontal stroke"
    }
    val release = dyeCenter()
    val initialSpread = spreadAcrossStroke()
    val initialPeak = (0 until side * side).maxOf(::coverageAt)
    repeat(18) { fluid.advance(dt) }
    check(fluid.visible && dyeCenter() > release + .6) { "Released dye did not travel with the remaining velocity" }
    check(spreadAcrossStroke() > initialSpread * 1.25 &&
        (0 until side * side).maxOf(::coverageAt) < initialPeak) {
        "The released wake should grow wider while losing strength"
    }
    repeat(150) { fluid.advance(dt) }
    check(!fluid.visible)
    val revision = fluid.revision
    repeat(30) { fluid.advance(dt) }
    check(fluid.revision == revision) { "An idle fluid field kept publishing textures" }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyFluidUsesLocalColors(cover: LyricsPresentation) {
    val width = 224
    val height = 144
    val fluid = ArtworkFlowFluid()
    repeat(6) { step ->
        val x = .17f + .031f * step
        fluid.move(Offset(x, -.10f), Offset(x + .031f, -.10f))
        fluid.advance(1f / 60f)
    }
    fun render(pointer: ArtworkFlowFluid?): IntArray {
        val scene = ImageComposeScene(width = width, height = height) {
            PlayerBackground(cover, reducedMotion = false, enhancedFlow = true, pointer = pointer) {
                PlaybackClock.Sample(0, true, 0, null)
            }
        }
        try {
            return scene.render(0).use { image ->
                Bitmap.makeFromImage(image).use { bitmap ->
                    IntArray(width * height) { bitmap.getColor(it % width, it / width) }
                }
            }
        } finally {
            scene.close()
        }
    }

    val base = render(null)
    val disturbed = render(fluid)
    val side = FLOW_FIELD_SIZE
    val rows = 4 until height - 4
    val columns = width / 2 until width - 4
    var changed = 0
    for (y in rows step 2) for (x in columns step 2) {
        val gx = (x + .5f) / width * side - .5f
        val gy = ((y + .5f - height / 2f) / width + .5f) * side - .5f
        val left = gx.toInt()
        val top = gy.toInt()
        val fx = gx - left
        val fy = gy - top
        fun velocity(channel: Int): Float {
            fun value(col: Int, row: Int) = (fluid.pixels[(row * side + col) * 4 + channel].toInt() and 255) - 128
            val above = value(left, top) * (1f - fx) + value(left + 1, top) * fx
            val below = value(left, top + 1) * (1f - fx) + value(left + 1, top + 1) * fx
            return above * (1f - fy) + below * fy
        }
        val dx = velocity(0)
        val dy = velocity(1)
        val at = y * width + x
        if (abs(dx) + abs(dy) < 4f || base[at] == disturbed[at]) continue
        changed++
        val sourceX = (x - dx * .37f * width / 255f).toInt().coerceIn(0, width - 2)
        val sourceY = (y - dy * .37f * width / 255f).toInt().coerceIn(0, height - 2)
        val neighbors = intArrayOf(base[sourceY * width + sourceX], base[sourceY * width + sourceX + 1],
            base[(sourceY + 1) * width + sourceX], base[(sourceY + 1) * width + sourceX + 1])
        check((0..16 step 8).all { shift ->
            val channel = component(disturbed[at], shift)
            channel in (neighbors.minOf { component(it, shift) } - 6)..(neighbors.maxOf { component(it, shift) } + 6)
        }) { "The wake introduced a pigment outside its neighboring backdrop colors" }
    }
    check(changed >= 60) { "The local refraction fixture did not produce enough visible change" }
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

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyPortraitSpectrum(cover: LyricsPresentation) {
    val hidden = mutableStateOf(false)
    val bass = mutableStateOf(false)
    val volume = mutableStateOf<Float?>(.5f)
    val reads = AtomicInteger()
    var starts = 0
    var stops = 0
    val tone = spectrumTone(62.0, .07f)
    val scene = ImageComposeScene(width = 320, height = 540) {
        PlayerPage(cover, RenderOptions(enhancedFlow = true, flowBassDisturbance = bass.value), Modifier,
            onPlayback = { PlaybackClock.Sample(1000, true, 0, 1f) }, onSeek = {}, onTransport = {},
            lyricsHidden = hidden, readVolume = { volume.value },
            readSpectrum = { reads.incrementAndGet(); tone },
            onSpectrumActive = { starts++ }, onSpectrumIdle = { stops++ }, lyrics = {})
    }
    try {
        var time = 0L
        fun settle() {
            repeat(12) { scene.render(time.also { time += 80_000_000L }).close() }
        }
        fun expectSampling(expected: Boolean) {
            settle()
            val before = reads.get()
            val deadline = System.nanoTime() + if (expected) 2_000_000_000L else 100_000_000L
            while (System.nanoTime() < deadline && reads.get() - before < 2) {
                Thread.sleep(18)
                scene.render(time.also { time += 18_000_000L }).close()
            }
            check(starts - stops == (if (expected) 1 else 0))
            check(if (expected) reads.get() >= before + 2 else reads.get() == before) {
                "Unexpected spectrum reads for hidden=${hidden.value}, bass=${bass.value}, volume=${volume.value}"
            }
        }
        expectSampling(false)
        check(starts == 0)
        hidden.value = true
        expectSampling(true)
        bass.value = true
        expectSampling(true)
        hidden.value = false
        expectSampling(true)
        check(starts == 1 && stops == 0) { "Switching consumers restarted the decoder" }
        bass.value = false
        expectSampling(false)
        check(stops == 1)
        volume.value = null
        hidden.value = true
        expectSampling(false)
        bass.value = true
        expectSampling(true)
    } finally {
        scene.close()
    }
    check(starts == 2 && stops == starts)
}

private fun verifySharedFlowArtwork() {
    val image = BufferedImage(512, 512, BufferedImage.TYPE_INT_RGB)
    fun encode() = java.io.ByteArrayOutputStream().use {
        javax.imageio.ImageIO.write(image, "png", it)
        it.toByteArray()
    }
    var bytes = encode()
    CoverPaletteReader { java.util.concurrent.CompletableFuture.completedFuture(bytes.copyOf()) }.use { reader ->
        val first = checkNotNull(reader.load("song-0").get())
        repeat(31) { check(reader.load("song-${it + 1}").get() === first) }
        val flow = first.flowArtwork
        check(flow.cached(false) == null && flow.cached(true) == null)
        val texture = flow.prepare(false)
        check(texture.width == 256 && texture.height == 256 && flow.cached(true) == null)
        check(reader.load("song-2").get()?.flowArtwork?.prepare(false) === texture)
        image.setRGB(0, 0, 0xff123456.toInt())
        bytes = encode()
        check(reader.load("song-2", refresh = true).get()?.artwork !== first.artwork)
    }
}
