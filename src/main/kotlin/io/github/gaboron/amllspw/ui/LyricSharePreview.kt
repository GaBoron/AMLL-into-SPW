package io.github.gaboron.amllspw.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

@Composable
internal fun SharePreview(card: ShareCard) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        val pages = updateTransition(card, label = "share template")
        pages.AnimatedContent(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)),
            contentKey = { it.template }, transitionSpec = {
                val direction = targetState.template.ordinal.compareTo(initialState.template.ordinal)
                val enter = slideInVertically(tween(260)) { direction * it / 3 } + fadeIn(tween(190))
                (enter togetherWith ExitTransition.KeepUntilTransitionsFinished)
                    .using(SizeTransform { _, _ -> tween(260) })
            }) { page ->
            val direction = remember(page.template) {
                page.template.ordinal.compareTo(pages.currentState.template.ordinal)
            }
            val angle = transition.animateFloat({ tween(260) }, label = "page turn") {
                if (it == EnterExitState.PreEnter) -68f * direction else 0f
            }
            PreviewRows(page, Modifier.graphicsLayer {
                rotationX = angle.value
                cameraDistance = maxOf(size.height * 2f, 1f)
            })
        }
    }
}

private data class MovingRow(
    val layout: ShareRowLayout,
    val left: Float = layout.x + layout.line.main.getLineLeft(0),
    val top: Float = layout.y,
    val fontSize: Float = layout.line.emPx,
    val opacity: Float = 1f,
    val translation: Float = if (layout.line.content.auxiliary.isEmpty()) 0f else 1f,
)

private class PreviewFrame(val height: Float, val rows: Map<Int, MovingRow>) {
    constructor(card: ShareCard) : this(card.height, card.rows.mapValues { MovingRow(it.value) })

    // Open a gap before revealing new ink. On removal, fade the ink before closing the gap.
    fun towards(target: PreviewFrame, progress: Float): PreviewFrame {
        val enter = ((progress - .6f) / .4f).coerceIn(0f, 1f)
        val exit = (progress / .35f).coerceAtMost(1f)
        val next = buildMap {
            for ((id, old) in rows) {
                val end = target.rows[id]
                if (end == null) {
                    if (exit < 1f) put(id, old.copy(opacity = old.opacity * (1f - exit)))
                    continue
                }
                val hiding = end.translation < old.translation
                put(id, MovingRow(
                    if (hiding && exit < 1f) old.layout else end.layout,
                    lerp(old.left, end.left, progress),
                    lerp(old.top, end.top, progress),
                    lerp(old.fontSize, end.fontSize, progress),
                    lerp(old.opacity, 1f, progress),
                    lerp(old.translation, end.translation, if (hiding) exit else enter),
                ))
            }
            for ((id, row) in target.rows) {
                if (id !in rows && enter > 0f) put(id, row.copy(opacity = enter))
            }
        }
        return PreviewFrame(lerp(height, target.height, progress), next)
    }
}

@Composable
private fun PreviewRows(card: ShareCard, modifier: Modifier) {
    var frame by remember { mutableStateOf(PreviewFrame(card)) }
    LaunchedEffect(card) {
        val start = frame
        val end = PreviewFrame(card)
        if (start.rows == end.rows && start.height == end.height) return@LaunchedEffect
        animate(0f, 1f, animationSpec = tween(260)) { progress, _ ->
            frame = start.towards(end, progress)
        }
        frame = end
    }
    Canvas(modifier.fillMaxWidth().aspectRatio(CARD_WIDTH / frame.height), "歌词图片预览") {
        val ratio = size.width / CARD_WIDTH
        withTransform({
            scale(ratio, ratio, Offset.Zero)
            inset(0f, 0f, size.width - CARD_WIDTH, size.height - frame.height)
        }) {
            card.drawFrame(this)
            for (row in frame.rows.values) {
                val layout = row.layout
                val origin = Offset(layout.x + layout.line.main.getLineLeft(0), layout.y)
                val zoom = row.fontSize / layout.line.emPx
                withTransform({
                    translate(row.left - origin.x, row.top - origin.y)
                    scale(zoom, zoom, origin)
                }) {
                    layout.draw(this, card.template.ink.copy(alpha = row.opacity), row.translation)
                }
            }
        }
    }
}
