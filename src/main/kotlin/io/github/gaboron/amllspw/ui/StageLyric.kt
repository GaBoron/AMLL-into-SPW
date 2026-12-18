package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.drawText
import io.github.gaboron.amllspw.timeline.WordAnimation

/** Paint below the live glyphs, inside the same transition, scroll, and opacity transforms. */
internal fun DrawScope.paintStageLyric(stage: PlayerStage, row: LineLayout, ms: Long,
    highlight: Float, ink: Color, still: Boolean): Color {
    val strength = highlight.coerceIn(0f, 1f)
    val em = row.emPx
    val text = row.main
    when (stage) {
        PlayerStage.TAPE -> {
            // Draw a strip of fluorescent ink behind each sung fragment, including wrapped RTL runs.
            val marker = Color(0xffff742d).copy(alpha = .86f * strength)
            if (row.line.hasWordTiming) {
                for (region in row.words) {
                    val progress = WordAnimation.progress(region.word, ms)
                    region.rects.forEachIndexed { i, box ->
                        val width = (progress * region.totalWidth - region.partOffsets[i]).coerceAtMost(box.width)
                        if (width > 0f) {
                            val left = if (region.rightToLeft) box.right - width else box.left
                            drawRect(marker, Offset(left, box.center.y - .43f * em), Size(width, .92f * em))
                        }
                    }
                }
            } else for (i in 0 until text.lineCount) {
                val start = text.getLineLeft(i)
                drawRect(marker, Offset(start, text.getLineTop(i) + .13f * em),
                    Size(text.getLineRight(i) - start, .92f * em))
            }
            return ink
        }
        PlayerStage.VINYL -> {
            val gold = Color(0xffffcb72)
            val width = text.size.width.toFloat()
            val y = text.size.height.toFloat() - .03f * em
            val progress = if (still) .5f else ((ms - row.line.startMs).toFloat() /
                (row.line.endMs - row.line.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
            val point = Offset(width * (.28f + .44f * progress), y)
            drawLine(gold.copy(alpha = .48f * strength), Offset(width * .28f, y), Offset(width * .72f, y),
                em * .029f)
            rotate(45f, point) {
                drawRect(gold.copy(alpha = strength), point - Offset(em * .065f, em * .065f), Size(em * .13f, em * .13f))
            }
            return lerp(ink, gold, strength)
        }
        PlayerStage.NEON -> {
            val cyan = Color(0xff67fff6)
            val offset = em * (.04f + if (still) 0f else .035f * (1f - strength))
            drawText(text, color = Color(0xffff339e), alpha = .52f * strength, topLeft = Offset(offset, offset))
            drawText(text, color = cyan, alpha = .21f * strength, topLeft = Offset(-offset, 0f))
            return lerp(ink, cyan, strength)
        }
        PlayerStage.POSTER -> {
            val yellow = Color(0xffffdf71)
            val gap = em * (if (still) .13f else .13f + .25f * (1f - strength))
            for (i in 0 until text.lineCount) {
                val y = text.getLineTop(i) + .1f * em
                val start = text.getLineLeft(i) - gap
                val end = text.getLineRight(i) + gap
                drawRect(Color.Black.copy(alpha = .62f * strength), Offset(start, y), Size(end - start, em * 1.09f))
            }
            return lerp(ink, yellow, strength)
        }
        PlayerStage.DEFAULT -> return ink
    }
}
