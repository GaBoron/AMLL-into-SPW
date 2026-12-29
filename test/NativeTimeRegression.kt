package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.poetry.TrackPoems
import io.github.gaboron.amllspw.timeline.*
import io.github.gaboron.amllspw.ui.BalancedLineBreaks
import io.github.gaboron.amllspw.ui.BreakToken
import kotlin.math.abs

internal fun verifyNativeTime() {
    var time = 0L
    PlaybackClock { time }.use { clock ->
        clock.seed("春🌱", 100, true)
        clock.sync("春🌱", 100, knownRate = 2.0)
        time = 100_000_000
        val start = clock.sample("春🌱")
        check(start.positionMs == 300L && start.playbackRate == 2f)
        clock.expectSeek("春🌱", 1_000)
        clock.expectSeek("春🌱", 8_000)
        clock.sync("春🌱", 1_000, seek = true)
        check(clock.sample("春🌱") == start)
        clock.sync("春🌱", 8_000, seek = true)
        clock.sync("春🌱", 300)
        check(clock.sample("春🌱").let { it.positionMs == 8_000L && it.seekGeneration == start.seekGeneration + 1 })
        clock.playing("春🌱", false)
        time += 2_000_000_000
        check(clock.now("春🌱") == 8_000L)
        clock.seed("new", 20, true)
        check(clock.now("春🌱") == 0L && clock.playbackRate("new") == 1f)
    }
    val display = FramePlaybackClock()
    check(display.sample(1000, 1, true) == 1000L)
    check(display.sample(1000, 16_000_001, true) == 1016L)
    check(display.sample(50, 32_000_001, true, 1) == 50L && display.discontinuity)

    for (damping in listOf(10f, 20f, 35f)) {
        val motion = SpringMotion(0f, 100f, damping)
        val preview = motion.preview(100f, .032f)
        check(motion.value == 0f && motion.velocity == 0f)
        motion.update(100f, .016f)
        check(abs(motion.update(100f, .016f) - preview) < .0001f)
    }
    // A matching target alone does not imply rest during a reversal or a delayed preview.
    val resting = SpringMotion()
    check(resting.preview(0f, .05f, 10f, .03f) > 0f)
    resting.transfer(0f, 10f)
    check(resting.update(0f, .016f) > 0f)
    resting.transfer(0f, 10f)
    check(resting.updateBounded(0f, .016f) == 0f && resting.velocity == 0f)

    val line = WordAnimation(listOf(LyricWord("长音", 0, 2000), LyricWord("end", 2000, 3000)), intArrayOf(2, 3), false)
    val progressOnly = line.frame(1000, includeTransforms = false)
    check(progressOnly.progress(0) == .5f && progressOnly.progress(1) == 0f)
    check(runCatching { progressOnly.peakGlow(0) }.isFailure)
    check(runCatching { progressOnly.transform(0, 0) }.isFailure)
    val frame = line.frame(1000)
    check(frame.progress(0) == .5f && frame.progress(1) == 0f)
    check(frame.peakGlow(0) > 0f && frame.transform(0, 0).glow > frame.transform(0, 1).glow)
    check(line.frame(1000, includeTransforms = false).progress(0) == .5f)
    check(line.frame(3500).progress(1) == 1f)
    val empty = WordAnimation(emptyList(), intArrayOf(), false)
    empty.frame(0, includeTransforms = false)
    empty.frame(0, includeTransforms = true)
    val dots = InterludeAnimation()
    val gap = LyricTimeline.Interlude(0, 9000, 1)
    dots.update(gap, 0, 0.0, true, true)
    dots.update(gap, 1200, 16.0, true, false)
    check(dots.snapshot.opacity > .99f && dots.snapshot.dots.any { it > 0f })
    dots.update(null, 9000, 16.0, true, false)
    check(dots.layoutInterval == gap && dots.snapshot.opacity in .01f..1f)
    dots.update(null, 100, 16.0, true, true)
    check(dots.layoutInterval == null && !dots.snapshot.active)
    val tokens = listOf(BreakToken("一，", 8.0), BreakToken("二", 4.0), BreakToken("三", 4.0))
    check(BalancedLineBreaks.calculate(tokens, 16.0, emptySet()).isEmpty())
    check(BalancedLineBreaks.calculate(tokens, 12.0, emptySet()).contentEquals(intArrayOf(1)))
    TrackPoems().use { poems ->
        val first = poems.forTrack("song")
        check(first.text.isNotBlank() && first == poems.forTrack("song"))
        check(first != poems.next("song"))
    }
    println("Native engine: clock isolation, seek ordering, springs, word batches, interludes and poetry passed")
}
