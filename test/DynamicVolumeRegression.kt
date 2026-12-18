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
import kotlin.math.*

internal fun verifyDynamicVolume() {
    for (previous in 0..100) {
        repeat(100) {
            val next = nextVolumePercent(previous)
            check(next in 0..100 && abs(next - previous) >= 20)
        }
    }
    var position = 0L
    var stored = .12f
    var playing = true
    val writes = mutableListOf<Float>()
    val steps = ArrayDeque(listOf(0, 100, 26, 84, 45))
    val volume = DynamicVolume({ stored }, { writes += it },
        detectBeats = { _, _ -> BeatGrid(500.0, 137.0) },
        nextPercent = { steps.removeFirst() }) { throw it }
    fun start() = volume.start("id|song") { PlaybackClock.Sample(position, playing, 0, 1f) }
    val session = checkNotNull(start())
    fun tick(ms: Long) {
        position = ms
        session.tick()
    }
    fun awaitBeat(active: DynamicVolume.Session) {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (active.level.value == null) {
            check(System.nanoTime() < deadline)
            active.tick()
            Thread.sleep(2)
        }
    }
    tick(0)
    tick(136)
    check(writes.isEmpty())
    tick(137)
    awaitBeat(session)
    check(session.level.value == 0f && writes.single() == 0f)
    tick(636)
    check(writes.size == 1)
    tick(637)
    check(session.level.value == 1f && writes.last() == 1f)
    stored = .92f
    tick(1136)
    check(writes == listOf(0f, 1f, 1f))
    tick(1137)
    check(writes.last() == .26f)
    playing = false
    tick(1510)
    check(session.level.value == null && writes.last() == stored)
    playing = true
    stored = 0f
    tick(2000)
    check(session.level.value == null && steps.size == 2)
    stored = .43f
    tick(2010)
    check(session.level.value == null)
    tick(2137)
    check(writes.last() == .84f)
    val next = checkNotNull(start())
    check(writes.last() == stored)
    awaitBeat(next)
    session.close()
    tick(4000)
    check(writes.last() == .45f)
    volume.close()
    next.tick()
    check(writes.last() == stored && start() == null)
    verifyPluginAudio()
    verifyVolumePage(null)
    verifyVolumePage(OriginalSettings(staticBackground = true, background = OriginalBackground.SOLID))
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyVolumePage(original: OriginalSettings?) {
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
            RenderOptions(dynamicVolume = active.value, reducedMotion = true).forSession(original), Modifier,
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
        active.value = true
        val right = expectLevel(1f..1f)
        check(!slider().config.contains(SemanticsActions.SetProgress))
        val rail = slider().boundsInRoot
        scene.sendPointerEvent(PointerEventType.Press, rail.center, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Move, Offset(rail.left, rail.center.y), type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Release, rail.center, type = PointerType.Touch)
        percent.set(0)
        position.set(2500L)
        val left = expectLevel(0f..0f)
        check(right - left > rail.width * .5f)
        playing.value = false
        expectLevel(stored..stored)
        percent.set(73)
        playing.value = true
        expectLevel(.73f.. .73f)
        expanded.value = false
        waitFor { live.get() == stored }
        expanded.value = true
        expectLevel(.73f.. .73f)
        external.value = true
        waitFor { live.get() == stored && bubble() == null && slider().config.contains(SemanticsActions.SetProgress) }
        external.value = false
        expectLevel(.73f.. .73f)
        active.value = false
        waitFor { live.get() == stored && bubble() == null && slider().config.contains(SemanticsActions.SetProgress) }
        active.value = true
        expectLevel(.73f.. .73f)
    } finally {
        scene.close()
    }
    check(live.get() == stored)
}
