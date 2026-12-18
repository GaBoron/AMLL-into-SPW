package io.github.gaboron.amllspw.verify

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.*
import io.github.gaboron.amllspw.spectrum.DynamicVolume
import io.github.gaboron.amllspw.spectrum.OutputMeter
import io.github.gaboron.amllspw.spectrum.SpectrumFrame
import io.github.gaboron.amllspw.spectrum.VolumeMode
import io.github.gaboron.amllspw.host.VolumeSwitches
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.*
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

private fun toneDb(db: Int) = SpectrumFrame(FloatArray(1024).apply {
    this[43] = 10.0.pow(db / 20.0).toFloat()
}, 48000)

internal fun verifyDynamicVolume() {
    var stored = .12f
    val output = mutableListOf<Float>()
    val volume = DynamicVolume({ stored }, { output += it }) { throw it }
    val reference = toneDb(-18)
    val beat = toneDb(-12)
    val valley = toneDb(-24)
    val step = 1f / 60
    val session = checkNotNull(volume.start())
    fun advance(frame: SpectrumFrame) = checkNotNull(session.accept(frame, step))
    check(abs(advance(reference) - .5f) < .001f)
    stored = .92f
    repeat(120) { check(abs(advance(reference) - .5f) < .001f) }
    check(output == listOf(.5f, .5f)) { "Should reapply the fixed level only when the host changes volume" }
    repeat(8) { advance(valley) }
    repeat(8) {
        val before = output.last()
        val first = advance(beat)
        val second = advance(beat)
        check(before > .64f && first < before - .14f && second < .43f) {
            "Beat was smoothed away: $before -> $first -> $second"
        }
        repeat(3) { check(advance(valley) <= second) { "Fallback released a hit before it was visible" } }
        repeat(6) { advance(valley) }
        check(output.last() > .64f) { "Fallback missed the rebound between hits" }
    }
    println("Dynamic volume: 60 Hz, 2-frame beats and 9-frame gaps, range ${output.min() * 100}–${output.max() * 100}%")
    check(session.accept(null, step) == null && output.last() == stored)
    for (invalid in listOf(toneDb(-80), toneDb(-18).copy(sampleRate = 5),
        SpectrumFrame(FloatArray(128) { Float.NaN }, 48000),
        SpectrumFrame(FloatArray(1024).apply { this[0] = 1f }, 44100))) {
        check(session.accept(invalid, step) == null && output.last() == stored)
    }
    check(advance(toneDb(-45)) == .85f)
    stored = 0f
    check(session.accept(valley, step) == null && output.last() == 0f)
    stored = .43f
    check(advance(toneDb(0)) == .08f)
    val next = checkNotNull(volume.start())
    check(output.last() == stored)
    check(next.accept(reference, step) == .5f)
    session.close()
    check(session.accept(beat, step) == null && output.last() == .5f)
    volume.close()
    check(next.accept(valley, step) == null && output.last() == stored && volume.start() == null)
    verifyOutputFeedback()
    verifyVolumeBeats()
    verifyPluginAudio()
    verifyVolumePage(null)
    verifyVolumePage(OriginalSettings(staticBackground = true, background = OriginalBackground.SOLID))
}

private fun verifyVolumeBeats() {
    val reference = 10.0.pow(-18.0 / 20).toFloat()
    val output = DynamicVolume({ .38f }, {}) { throw it }
    val session = checkNotNull(output.start())
    val bed = toneDb(-18)
    // A kick in a compressed mix changes the broadband level by less than 2 dB.
    val kick = toneDb(-18).apply { magnitudes[3] = .09f }
    val step = .008f
    val history = ArrayDeque(List(4) { .5f })
    fun tick(frame: SpectrumFrame?): Float {
        if (frame != null) session.accept(frame, 2 * step)
        val gain = history.removeFirst() * 2
        session.observe(reference * gain * gain, step)
        return checkNotNull(session.level.value).also { history.addLast(it) }
    }
    repeat(20) { tick(bed) }
    repeat(6) {
        val levels = List(30) { i -> tick(when {
            i == 0 -> kick
            i % 2 == 0 -> bed
            else -> null
        }) }
        check(levels.first() < .39f && levels.slice(2..8).all { it < .32f }) {
            "The output loop cancelled a short kick: $levels"
        }
        check(levels[16] > .46f && levels.last() in .47f.. .53f) { "No distinct rebound: $levels" }
        if (it == 0) println("Volume beat at 8 ms intervals: ${levels.map { sample -> (sample * 100).roundToInt() }}")
    }
    repeat(80) { tick(kick) }
    repeat(40) { check(tick(kick) in .495f.. .505f) { "Sustained bass kept retriggering the dip" } }
    // Output-only operation still holds a single loud sample, then respects mute immediately.
    session.observe(reference * 3, step)
    repeat(6) { session.observe(reference, step) }
    check(checkNotNull(session.level.value) < .36f)
    session.observe(0f, step)
    check(session.level.value == null)
    output.close()
}

private fun verifyOutputFeedback() {
    val reference = 10.0.pow(-18.0 / 20).toFloat()
    val step = .008f
    val writes = mutableListOf<Float>()
    val output = DynamicVolume({ .23f }, { writes += it }) { throw it }
    val session = checkNotNull(output.start())
    val unchangedSong = toneDb(-18)
    fun listen(peak: Float): Float {
        session.observe(peak, step)
        val applied = writes.last()
        check(session.accept(unchangedSong, step) == applied) { "Source FFT overrode live output" }
        return applied
    }
    check(abs(listen(reference) - .5f) < .001f)
    val boost = listen(reference / 4)
    val cut = listen(reference * 2)
    check(boost > .56f && cut < .48f) { "First sample didn't follow output changes: $boost, $cut" }
    // Simulate a player whose volume has a quadratic response and a 32 ms output delay.
    val delayed = ArrayDeque(List(4) { .5f })
    fun settle(attenuation: Float): Float {
        val levels = List(120) {
            val gain = delayed.removeFirst() * 2
            listen(reference * gain * gain * attenuation).also { delayed.addLast(it) }
        }
        val tail = levels.takeLast(20)
        check(tail.max() - tail.min() < .003f) { "Feedback oscillated on a steady tone: $tail" }
        return levels.last()
    }
    val normal = settle(1f)
    val lower = settle(.25f)
    check(lower > normal + .1f && abs(settle(1f) - normal) < .002f)
    println("Output feedback: fixed source, 12 dB attenuation, first 8 ms step=$boost, delayed response=$normal -> $lower")
    session.observe(0f, step)
    check(session.accept(unchangedSong, step) == null && writes.last() == .23f)
    session.observe(null, step)
    check(session.accept(unchangedSong, step) == .5f)
    output.close()
    session.observe(reference, step)
    check(writes.last() == .23f)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyVolumePage(original: OriginalSettings?) {
    val stored = .39f
    val playing = AtomicReference<SpectrumFrame?>(toneDb(-24))
    val warnings = mutableListOf<String>()
    val switches = VolumeSwitches { warnings.add(it) }
    val active = mutableStateOf(switches.select(false, false))
    val expanded = mutableStateOf(true)
    val external = mutableStateOf(false)
    val live = AtomicReference(stored)
    val measured = AtomicReference<Float?>(null)
    val volume = DynamicVolume({ stored }, live::set, openMeter = {
        object : OutputMeter {
            private val owner = Thread.currentThread()
            override fun peak() = measured.get()
            override fun close() = check(Thread.currentThread() === owner)
        }
    }) { throw it }
    val scene = ImageComposeScene(width = 900, height = 540) {
        PlayerPage(LyricsPresentation(trackKey = "test|song", durationMs = 45000, externalPlayback = external.value),
            RenderOptions(volumeMode = active.value, reducedMotion = true).forSession(original), Modifier,
            onPlayback = { PlaybackClock.Sample(2000, playing.get() != null, 0, 1f) },
            onTransport = {}, onSeek = {}, readVolume = { stored }, onVolume = { error("Manual volume change") },
            readSpectrum = playing::get, dynamicVolume = volume, pageExpanded = expanded.value, lyrics = {})
    }
    try {
        var time = 0L
        fun render() { scene.render(time.also { time += 16_666_667L }).close() }
        fun nodes() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        fun slider() = nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("音量") }
        fun bubble() = nodes().singleOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.endsWith("%") } == true
        }
        fun waitFor(condition: () -> Boolean) {
            val deadline = System.nanoTime() + 3_000_000_000L
            do {
                render()
                if (condition()) return
                Thread.sleep(16)
            } while (System.nanoTime() < deadline)
            error("Volume did not settle: live=${live.get()}, slider=${slider().config}, bubble=${bubble()?.config}")
        }
        fun expectLevel(range: ClosedFloatingPointRange<Float>): Float {
            waitFor {
                val level = slider().config[SemanticsProperties.ProgressBarRangeInfo].current
                level in range && abs(level - live.get()) < .01f &&
                    bubble()?.config?.get(SemanticsProperties.Text)?.single()?.text == "${(level * 100).roundToInt()}%"
            }
            val label = checkNotNull(bubble()).boundsInRoot
            val rail = slider().boundsInRoot
            check(label.width > 0 && label.height > 0 && label.left >= rail.left && label.right <= rail.right &&
                label.bottom < rail.top) { "Volume bubble outside rail: $label vs $rail" }
            return label.center.x
        }
        render()
        check(bubble() == null && slider().config.contains(SemanticsActions.SetProgress))
        active.value = switches.select(true, false)
        val right = expectLevel(.68f.. .73f)
        check(!slider().config.contains(SemanticsActions.SetProgress))
        measured.set(.7f)
        expectLevel(.18f.. .27f)
        measured.set(.01f)
        expectLevel(.76f.. .85f)
        measured.set(null)
        expectLevel(.68f.. .73f)
        val rail = slider().boundsInRoot
        scene.sendPointerEvent(PointerEventType.Press, rail.center, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Move, Offset(rail.left, rail.center.y), type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Release, rail.center, type = PointerType.Touch)
        playing.set(toneDb(-12))
        val left = expectLevel(.28f.. .33f)
        check(right - left > rail.width * .3f) { "Bubble did not follow the beat: $left..$right" }
        playing.set(null)
        expectLevel(stored..stored)
        playing.set(toneDb(0))
        expectLevel(.08f.. .09f)
        playing.set(toneDb(-45))
        expectLevel(.84f.. .85f)
        expanded.value = false
        waitFor { live.get() == stored }
        expanded.value = true
        expectLevel(.84f.. .85f)
        external.value = true
        waitFor { live.get() == stored && bubble() == null && slider().config.contains(SemanticsActions.SetProgress) }
        external.value = false
        expectLevel(.84f.. .85f)
        active.value = switches.select(false, true)
        check(active.value == VolumeMode.GAIN)
        expectLevel(.14f.. .16f)
        check(!slider().config.contains(SemanticsActions.SetProgress))
        playing.set(toneDb(0))
        expectLevel(.84f.. .85f)
        repeat(3) { active.value = switches.select(true, true) }
        check(warnings == listOf("谁让你都开的？"))
        waitFor { live.get() == stored && bubble() == null && slider().config.contains(SemanticsActions.SetProgress) }
        active.value = switches.select(true, false)
        expectLevel(.08f.. .09f)
        active.value = switches.select(false, false)
        waitFor { live.get() == stored && bubble() == null && slider().config.contains(SemanticsActions.SetProgress) }
        active.value = switches.select(false, true)
        expectLevel(.84f.. .85f)
        check(switches.select(true, true) == null && warnings.size == 2)
    } finally {
        scene.close()
    }
    check(live.get() == stored)
}
