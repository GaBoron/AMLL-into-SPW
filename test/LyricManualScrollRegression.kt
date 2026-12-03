@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package io.github.gaboron.amllspw.verify

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.GroupLayout
import io.github.gaboron.amllspw.ui.LyricRowExtent
import io.github.gaboron.amllspw.ui.ViewportMotion
import io.github.gaboron.amllspw.ui.layoutLyrics
import io.github.gaboron.amllspw.ui.spaceLyricRowsDuringScroll
import kotlin.math.abs

internal fun verifyLyricManualScroll() {
    val rows = floatArrayOf(8f, 62f, 116f, 330f, 384f)
    val painted = spaceLyricRowsDuringScroll(rows, List(rows.size) { LyricRowExtent(0f, 48f) },
        focus = 1, viewport = 420f, rowHeight = 52f, momentum = 1f)
    check(painted[1] - painted[0] in 51.9f..53.9f && painted[4] - painted[3] > 60f) {
        "Manual spacing must leave an ink gap at the exit and expand the entrance"
    }

    val lyricLines = List(14) { index ->
        val start = index * 1_000L
        LyricLine(start, start + 950, listOf(LyricWord("Line ${index + 1}", start, start + 950)),
            translation = if (index % 2 == 0) "Translation" else "", group = index)
    }
    val document = LyricDocument(lyricLines, LyricDocument.Origin.TTML)
    var groups = emptyList<GroupLayout>()
    val scene = ImageComposeScene(width = 420, height = 420) {
        val measurer = rememberTextMeasurer()
        val layouts = remember(measurer) {
            layoutLyrics(document, measurer, width = 380, fontSize = 30f, showSecondary = true,
                romanization = false, translation = true)
        }
        SideEffect { groups = layouts }
    }
    try {
        scene.render(0L).close()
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
    println("Lyrics manual scroll: edge spacing, ink bounds, direction, settling and follow behavior passed")
}
