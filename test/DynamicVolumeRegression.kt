package io.github.gaboron.amllspw.verify

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.*
import io.github.gaboron.amllspw.spectrum.BeatGrid
import io.github.gaboron.amllspw.spectrum.DynamicVolume
import io.github.gaboron.amllspw.spectrum.nextVolumePercent
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.*
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun verifyDynamicVolume() {
    for (previous in 0..100) {
        repeat(100) {
            val next = nextVolumePercent(previous)
            check(next in 0..100 && abs(next - previous) >= 20)
        }
    }
    var position = 0L
    var generation = 0L
    var stored = .12f
    var playing = true
    val writes = mutableListOf<Float>()
    val steps = ArrayDeque(listOf(0, 100, 26, 84, 45, 92))
    val volume = DynamicVolume({ stored }, { writes += it },
        detectBeats = { _, _ -> null },
        nextPercent = { steps.removeFirst() }) { throw it }
    fun start(song: String = "song") = volume.start("id|$song") { PlaybackClock.Sample(position, playing, generation, 1f) }
    val session = checkNotNull(start())
    fun tick(ms: Long) {
        position = ms
        session.tick()
    }
    // No successful scan is required to start, seek, resume or change songs.
    tick(0)
    check(session.level.value == 0f && writes.single() == 0f)
    tick(499)
    check(writes.size == 1)
    tick(500)
    check(session.level.value == 1f && writes.last() == 1f)
    stored = .92f
    tick(999)
    check(writes == listOf(0f, 1f, 1f))
    tick(1000)
    check(writes.last() == .26f)
    playing = false
    tick(1510)
    check(session.level.value == null && writes.last() == stored)
    playing = true
    stored = 0f
    tick(2000)
    check(session.level.value == null && steps.size == 3)
    stored = .43f
    tick(2010)
    check(writes.last() == .84f)
    generation++
    tick(123)
    check(writes.last() == .45f)
    val next = checkNotNull(start("second"))
    check(writes.last() == stored)
    next.tick()
    session.close()
    tick(4000)
    check(writes.last() == .92f)
    volume.close()
    next.tick()
    check(writes.last() == stored && start() == null)
    verifyPluginAudio()
    verifyVolumePage(null)
    verifyVolumePage(null, PlayerStage.NEON)
    verifyVolumePage(OriginalSettings(staticBackground = true, background = OriginalBackground.SOLID))
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyVolumePage(original: OriginalSettings?, stage: PlayerStage = PlayerStage.DEFAULT) {
    val stored = .39f
    val playing = mutableStateOf(true)
    val active = mutableStateOf(false)
    val expanded = mutableStateOf(true)
    val external = mutableStateOf(false)
    val live = AtomicReference(stored)
    val percent = AtomicReference(100)
    val position = AtomicReference(2000L)
    val volume = DynamicVolume({ stored }, live::set, detectBeats = { _, _ -> BeatGrid(500.0, 0.0) },
        nextPercent = { percent.get() }) { throw it }
    val scene = ImageComposeScene(width = 900, height = 540) {
        PlayerPage(LyricsPresentation(trackKey = "test|song", durationMs = 45000, externalPlayback = external.value),
            RenderOptions(dynamicVolume = active.value, reducedMotion = true).withStage(stage).forSession(original), Modifier,
            onPlayback = { PlaybackClock.Sample(position.get(), playing.value, 0, 1f) },
            onTransport = {}, onSeek = {}, readVolume = { stored }, onVolume = { error("Manual volume change") },
            readSpectrum = { null }, dynamicVolume = volume, pageExpanded = expanded.value, lyrics = {})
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
            val control = slider()
            val readout = bubble()
            error("Volume did not settle: original=${original != null}, live=${live.get()}, " +
                "slider=${control.config} at ${control.boundsInRoot}, bubble=${readout?.config} at ${readout?.boundsInRoot}")
        }
        fun expectLevel(expected: Float) {
            val percentText = "${(expected * 100).roundToInt()}%"
            waitFor {
                val control = slider()
                val readout = bubble() ?: return@waitFor false
                val level = control.config[SemanticsProperties.ProgressBarRangeInfo].current
                if (level != expected || live.get() != expected) return@waitFor false
                if (readout.config[SemanticsProperties.Text].single().text != percentText) return@waitFor false

                val label = readout.boundsInRoot
                val rail = control.boundsInRoot
                check(label.width > 0 && label.height > 0 && label.left >= rail.left && label.right <= rail.right &&
                    label.bottom < rail.top) { "Volume bubble outside rail: $label vs $rail" }

                // Original mode updates the number before the spring moves the bubble.
                // Reaching opposite outer quarters requires more than half a rail of travel.
                val relativeX = (label.center.x - rail.left) / rail.width
                when (expected) {
                    1f -> relativeX > .75f
                    0f -> relativeX < .25f
                    else -> true
                }
            }
        }
        render()
        check(bubble() == null && slider().config.contains(SemanticsActions.SetProgress))
        active.value = true
        expectLevel(1f)
        check(!slider().config.contains(SemanticsActions.SetProgress))
        val rail = slider().boundsInRoot
        if (stage == PlayerStage.NEON) check(rail.height < PLAYER_SPECTRUM_HEIGHT_DP)
        scene.sendPointerEvent(PointerEventType.Press, rail.center, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Move, Offset(rail.left, rail.center.y), type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Release, rail.center, type = PointerType.Touch)
        percent.set(0)
        position.set(2500L)
        expectLevel(0f)
        playing.value = false
        expectLevel(stored)
        percent.set(73)
        playing.value = true
        expectLevel(.73f)
        expanded.value = false
        waitFor { live.get() == stored }
        expanded.value = true
        expectLevel(.73f)
        external.value = true
        waitFor { live.get() == stored && bubble() == null && slider().config.contains(SemanticsActions.SetProgress) }
        external.value = false
        expectLevel(.73f)
        active.value = false
        waitFor { live.get() == stored && bubble() == null && slider().config.contains(SemanticsActions.SetProgress) }
        active.value = true
        expectLevel(.73f)
    } finally {
        scene.close()
    }
    check(live.get() == stored)
}
