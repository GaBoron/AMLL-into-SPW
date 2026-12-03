@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.GroupLayout
import io.github.gaboron.amllspw.ui.LyricPointerState
import io.github.gaboron.amllspw.ui.LyricRowExtent
import io.github.gaboron.amllspw.ui.ViewportMotion
import io.github.gaboron.amllspw.ui.layoutLyrics
import io.github.gaboron.amllspw.ui.lyricHover
import io.github.gaboron.amllspw.ui.scrollEdgeOffset
import io.github.gaboron.amllspw.ui.spaceLyricRowsDuringScroll
import kotlin.math.abs

internal fun verifyLyricManualScroll() {
    val rows = floatArrayOf(8f, 62f, 116f, 330f, 384f)
    val extents = List(rows.size) { LyricRowExtent(0f, 48f) }
    val painted = spaceLyricRowsDuringScroll(rows, extents,
        focus = 1, viewport = 420f, rowHeight = 52f, momentum = 1f)
    check(painted[1] - painted[0] in 51.9f..53.9f && painted[4] - painted[3] > 60f) {
        "Manual spacing must leave an ink gap at the exit and expand the entrance"
    }
    val extraEntranceGap = (scrollEdgeOffset(408f, 420f, 52f, 1f) - scrollEdgeOffset(354f, 420f, 52f, 1f)) * 1.5f
    check(abs(painted[4] - painted[3] - 54f - extraEntranceGap) < .001f) { "The lyric spacing must use the 1.5× strength" }
    val anchored = spaceLyricRowsDuringScroll(rows, extents, focus = 1, viewport = 420f, rowHeight = 52f,
        momentum = 1f, anchorY = 84f)
    check(abs(anchored[1] - rows[1]) < .001f && abs(anchored[4] - anchored[3] - (painted[4] - painted[3])) < .001f) {
        "The group at the pointer must stay pinned after spacing constraints are applied"
    }
    val atGap = spaceLyricRowsDuringScroll(rows, extents, focus = 1, viewport = 420f, rowHeight = 52f,
        momentum = 1f, anchorY = 59f)
    val gapShift = ((painted[0] - rows[0]) + (painted[1] - rows[1])) / 2
    check(abs(atGap[3] - (painted[3] - gapShift)) < .001f) { "The wheel anchor must blend between neighboring groups" }

    val lyricLines = List(14) { index ->
        val start = index * 1_000L
        LyricLine(start, start + 950, listOf(LyricWord("Line ${index + 1}", start, start + 950)),
            translation = if (index % 2 == 0) "Translation" else "", group = index)
    }
    val document = LyricDocument(lyricLines, LyricDocument.Origin.TTML)
    val pointer = LyricPointerState()
    var groups = emptyList<GroupLayout>()
    val scene = ImageComposeScene(width = 420, height = 420) {
        Box(Modifier.fillMaxSize().lyricHover(pointer))
        val measurer = rememberTextMeasurer()
        val layouts = remember(measurer) {
            layoutLyrics(document, measurer, width = 380, fontSize = 30f, showSecondary = true,
                romanization = false, translation = true)
        }
        SideEffect { groups = layouts }
    }
    try {
        scene.render(0L).close()
        scene.sendPointerEvent(PointerEventType.Scroll, Offset(80f, 136f), type = PointerType.Mouse, scrollDelta = Offset(0f, 1f))
        scene.sendPointerEvent(PointerEventType.Move, Offset(80f, 270f), type = PointerType.Mouse)
        check(pointer.wheelAnchorY == 136f) { "Pointer movement must not displace an in-flight wheel anchor" }
        scene.sendPointerEvent(PointerEventType.Press, Offset(80f, 270f), type = PointerType.Touch)
        check(pointer.wheelAnchorY == null) { "A fresh drag must not inherit a wheel anchor" }
    } finally {
        scene.close()
    }
    check(groups.size == lyricLines.size)

    val viewport = ViewportMotion().apply { height = 420f }
    var now = 1_000_000_000L
    fun frame(active: Int = 5, seek: Boolean = false, immediate: Boolean = false): List<ViewportMotion.RowMotion> {
        now += 16_666_667L
        return viewport.update(groups, active, active * 1_000L + 200, 1f / 60f, now, seek,
            immediate = immediate, footerHeight = 60f)
    }
    fun List<ViewportMotion.RowMotion>.displacement() = maxOf { abs(it.paintY - it.y.value) }
    frame()
    val following = frame(active = 6)
    check(following.displacement() == 0f && following.any { abs(it.y.velocity) > .5f }) {
        "Automatic playback used the manual edge effect"
    }
    repeat(60) { frame() }

    viewport.scroll(-90f)
    val forward = frame()
    val middle = forward.first { it.y.value in 120f..215f }
    check(middle.paintY < middle.y.value - 2f) { "A manual scroll must pull the middle rows toward the exit" }
    repeat(35) { frame() }
    check(frame().displacement() == 0f && viewport.isManual(now)) {
        "The spacing must settle before manual browsing returns to playback"
    }

    viewport.scroll(90f)
    val backward = frame()
    val backwardsMiddle = backward.first { it.y.value in 120f..215f }
    check(backwardsMiddle.paintY > backwardsMiddle.y.value + 2f) { "Reversing manual scroll must reverse the displacement" }
    check(frame(seek = true).displacement() == 0f) { "Seeking must clear the manual displacement" }

    viewport.scroll(-90f)
    check(frame(immediate = true).displacement() == 0f) { "Disabling motion must skip manual spacing" }
    viewport.scroll(-90f)
    check(frame().displacement() > 2f)
    viewport.follow()
    check(frame().displacement() == 0f) { "Explicit follow must clear manual spacing" }
    repeat(35) { frame() }
    val beforeWheel = frame()
    val pinnedIndex = beforeWheel.indexOfFirst { it.y.value in 120f..215f }
    val originalY = beforeWheel[pinnedIndex].y.value
    viewport.scroll(-72f, anchorY = originalY + 16f)
    val wheel = frame()
    check(wheel[pinnedIndex].y.value < originalY &&
        abs(wheel[pinnedIndex].paintY - wheel[pinnedIndex].y.value) < .001f && wheel.displacement() > 2f) {
        "Wheel scrolling must move the list while leaving the cursor's group free of extra displacement"
    }
    println("Lyrics manual scroll: edge spacing, wheel anchor, ink bounds, settling and follow behavior passed")
}
