package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.drawText

/** Paint below the live glyphs, inside the same transition, scroll, and opacity transforms. */
internal fun DrawScope.paintStageLyric(stage: PlayerStage, row: LineLayout, ms: Long,
    highlight: Float, ink: Color, still: Boolean): Color {
    val strength = highlight.coerceIn(0f, 1f)
    val em = row.emPx
    val text = row.main
    when (stage) {
        PlayerStage.PEACH -> return lerp(ink, Color(0xffbc4034), strength)
        PlayerStage.COLLECTION -> return lerp(ink, collectionRose, strength)
        PlayerStage.SUNLIT -> return lerp(ink, sunlitLyric, strength)
        PlayerStage.TAPE -> {
            val marker = Color(0xffff742d).copy(alpha = .86f * strength)
            paintSungSweep(row, ms, marker, underline = false)
            return ink
        }
        PlayerStage.VINYL -> {
            val gold = Color(0xffffcb72)
            val width = text.size.width.toFloat()
            val y = row.baseBands.last().bottom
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
        PlayerStage.VECTOR, PlayerStage.PRISM -> return lerp(ink, prismIce, strength)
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
            for (band in row.baseBands) {
                if (band.isEmpty) continue
                drawRect(Color.Black.copy(alpha = .62f * strength), Offset(band.left - gap, band.top),
                    Size(band.width + gap * 2, band.height))
            }
            return lerp(ink, yellow, strength)
        }
        PlayerStage.ORRERY, PlayerStage.HARBOR -> {
            val sky = stage == PlayerStage.ORRERY
            val accent = (if (sky) starGold else harborLight).copy(alpha = strength)
            row.sungSweep.forEachRun(ms) { index, origin, edge ->
                val band = row.baseBands[index]
                val at = Offset(edge, band.bottom)
                if (sky) {
                    drawLine(accent, Offset(origin, at.y), at, em * .027f)
                    drawStar(at, em * .17f, accent)
                } else {
                    val radius = em * (if (still) .23f else .23f + .07f * kotlin.math.sin(ms.mod(1200) * .005236f))
                    drawOval(accent, at - Offset(radius, radius * .24f), Size(radius * 2, radius * .48f),
                        style = Stroke(em * .024f))
                    drawCircle(accent, em * .056f, at)
                }
            }
            return lerp(ink, if (sky) starGold else Color.White, strength)
        }
        PlayerStage.COMIC, PlayerStage.DEFAULT -> return ink
    }
}
