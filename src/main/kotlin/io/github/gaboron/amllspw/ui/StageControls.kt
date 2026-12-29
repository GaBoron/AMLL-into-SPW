package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp

private val amber = Color(0xffffcc80)
private val vermilion = Color(0xffe5461e)
private val lemon = Color(0xffffde71)
private val electric = Brush.horizontalGradient(listOf(Color(0xff57faff), Color(0xffa97eff), Color(0xffff53bb)))

@Composable
internal fun StagePlayKey(stage: PlayerStage, content: @Composable () -> Unit) {
    if (stage == PlayerStage.DEFAULT || LocalBadApple.current) {
        content()
        return
    }
    val modifier = when (stage) {
        PlayerStage.PEACH -> Modifier.background(peachCoral, CircleShape)
        PlayerStage.COLLECTION -> Modifier.background(collectionRose, CircleShape)
        PlayerStage.VECTOR -> Modifier.vectorPlayKey()
        PlayerStage.VINYL -> Modifier.background(amber, CircleShape)
        PlayerStage.SUNLIT -> Modifier.background(sunlitGold, CircleShape)
        PlayerStage.TAPE -> Modifier.background(vermilion, RoundedCornerShape(14))
        PlayerStage.PRISM -> Modifier.background(Color(0x403e89ff), CircleShape).border(1.dp, prismIce, CircleShape)
        PlayerStage.NEON -> Modifier.background(Color(0xff221343), CircleShape).border(2.dp, electric, CircleShape)
        PlayerStage.POSTER -> Modifier.border(1.5.dp, lemon, CircleShape)
        PlayerStage.ORRERY -> Modifier.background(starGold, CircleShape)
        PlayerStage.HARBOR -> Modifier.background(Color(0x4054cfff), CircleShape).border(1.dp, harborLight, CircleShape)
        PlayerStage.COMIC -> Modifier.background(comicPink, RoundedCornerShape(30)).border(2.dp, comicInk, RoundedCornerShape(30))
        PlayerStage.DEFAULT -> Modifier
    }
    val tint = when (stage) {
        PlayerStage.VINYL -> Color(0xff301411)
        PlayerStage.TAPE, PlayerStage.COLLECTION, PlayerStage.PEACH -> Color.White
        PlayerStage.POSTER -> lemon
        PlayerStage.ORRERY -> Color(0xff08232c)
        else -> LocalPlayerColor.current
    }
    Box(modifier) { CompositionLocalProvider(LocalPlayerColor provides tint, content = content) }
}

/** Retain the slider's existing hit target, hover expansion, seek preview and keyboard handling. */
internal fun DrawScope.drawStageProgress(stage: PlayerStage, progress: Float, height: Float) {
    val x = size.width * progress
    val y = center.y
    val h = height * if (stage == PlayerStage.TAPE) .84f else .45f
    val top = Offset(0f, y - h / 2)
    val thumb = Offset(x, y)
    val dark = stage == PlayerStage.PEACH || stage == PlayerStage.COLLECTION || stage == PlayerStage.TAPE || stage == PlayerStage.COMIC || stage == PlayerStage.SUNLIT
    drawRect(if (dark) Color(0x3529211b) else Color(0x48ffffff), top, Size(size.width, h))
    when (stage) {
        PlayerStage.COLLECTION -> {
            drawRect(collectionRose, top, Size(x, h))
            rotate(45f, thumb) {
                val r = h / 2 + 2.dp.toPx()
                drawRect(collectionRose, thumb - Offset(r, r), Size(r * 2, r * 2))
            }
        }
        PlayerStage.SUNLIT -> {
            drawRect(Color(stage.controls.primary), top, Size(x, h))
            drawCircle(sunlitGold, h * .5f + 2.dp.toPx(), thumb)
        }
        PlayerStage.VINYL -> {
            drawRect(amber, top, Size(x, h))
            rotate(45f, thumb) {
                val r = h / 2 + 2.dp.toPx()
                drawRect(amber, thumb - Offset(r, r), Size(r * 2, r * 2))
            }
        }
        PlayerStage.TAPE -> {
            drawRect(vermilion, top, Size(x, h))
            val w = 2.dp.toPx()
            drawRect(Color(0xff282621), Offset(x - w, y - h * .7f), Size(w * 2, h * 1.4f))
        }
        PlayerStage.VECTOR, PlayerStage.PRISM -> {
            drawRect(prismIce, top, Size(x, h))
            drawCircle(prismIce.copy(alpha = .24f), h + 4.dp.toPx(), thumb)
            drawCircle(Color.White, h * .5f + 2.dp.toPx(), thumb)
        }
        PlayerStage.NEON -> {
            drawRect(electric, top, Size(x, h))
            drawCircle(Color(0x74ff52ab), h * .5f + 5.dp.toPx(), thumb)
            drawCircle(Color.White, h * .5f + 2.dp.toPx(), thumb)
        }
        PlayerStage.PEACH -> {
            drawRect(peachCoral, top, Size(x, h))
            drawCircle(peachCoral, h + 2.dp.toPx(), thumb)
        }
        PlayerStage.POSTER -> {
            drawRect(lemon, top, Size(x, h))
            drawCircle(lemon, h * .5f + 2.dp.toPx(), thumb)
        }
        PlayerStage.ORRERY -> {
            drawRect(starGold, top, Size(x, h))
            drawStar(thumb, h + 5.dp.toPx(), starGold)
        }
        PlayerStage.COMIC -> {
            drawRect(comicInk, top, Size(x, h))
            drawCircle(comicInk, h + 4.dp.toPx(), thumb)
            drawCircle(comicPink, h + 2.dp.toPx(), thumb)
        }
        PlayerStage.HARBOR -> {
            drawRect(harborLight, top, Size(x, h))
            drawCircle(harborLight.copy(alpha = .27f), h + 6.dp.toPx(), thumb)
            drawCircle(harborLight, h * .5f + 2.dp.toPx(), thumb)
        }
        PlayerStage.DEFAULT -> Unit
    }
}
