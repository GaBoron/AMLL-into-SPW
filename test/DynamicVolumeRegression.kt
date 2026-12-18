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
import io.github.gaboron.amllspw.spectrum.VolumeStep
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.*
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

internal fun verifyDynamicVolume() {
    var stored = .12f
    var playing = true
    val writes = mutableListOf<Float>()
    val steps = ArrayDeque(listOf(
        VolumeStep(0, 500), VolumeStep(100, 1000), VolumeStep(26, 740), VolumeStep(84, 700), VolumeStep(45, 820),
    ))
    val volume = DynamicVolume({ stored }, { writes += it }, nextStep = steps::removeFirst) { throw it }
    fun start() = volume.start("id|song") { PlaybackClock.Sample(0, playing, 0, 1f) }
    val session = checkNotNull(start())
    session.tick(0L)
    check(session.level.value == 0f && writes.single() == 0f)
    session.tick(499_999_999L)
    check(writes.size == 1)
    session.tick(500_000_000L)
    check(session.level.value == 1f && writes.last() == 1f)
    stored = .92f
    session.tick(1_499_999_999L)
    check(writes == listOf(0f, 1f, 1f))
    session.tick(1_500_000_000L)
    check(writes.last() == .26f)
    playing = false
    session.tick(1_510_000_000L)
    check(session.level.value == null && writes.last() == stored)
    playing = true
    stored = 0f
    session.tick(2_000_000_000L)
    check(session.level.value == null && steps.size == 2)
    stored = .43f
    session.tick(2_010_000_000L)
    check(writes.last() == .84f)
    val next = checkNotNull(start())
    check(writes.last() == stored)
    next.tick(0L)
    session.close()
    session.tick(4_000_000_000L)
    check(writes.last() == .45f)
    volume.close()
    next.tick(5_000_000_000L)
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
    val volume = DynamicVolume({ stored }, live::set, nextStep = { VolumeStep(percent.get(), 500) }) { throw it }
    val scene = ImageComposeScene(width = 900, height = 540) {
        PlayerPage(LyricsPresentation(trackKey = "test|song", durationMs = 45000, externalPlayback = external.value),
            RenderOptions(dynamicVolume = active.value, reducedMotion = true).forSession(original), Modifier,
            onPlayback = { PlaybackClock.Sample(2000, playing.value, 0, 1f) },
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
