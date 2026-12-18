package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun PlayerQueueHeader(
    count: Int?, ink: Color, reducedMotion: Boolean, orderMotion: Transition<Boolean>?, onOrderChange: (Boolean) -> Unit,
    onLocate: (() -> Unit)?, onClear: (() -> Unit)?, canLocate: Boolean, canClear: Boolean,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp)) {
        val compact = maxWidth < 316.dp
        Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
            val titleStyle = TextStyle(ink, if (compact) 14.sp else 18.sp, FontWeight.SemiBold)
            val countStyle = TextStyle(ink.copy(alpha = .67f), if (compact) 11.sp else 13.sp)
            if (compact) {
                Column(Modifier.weight(1f)) {
                    BasicText("播放列表", style = titleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (count != null) BasicText("$count 首", style = countStyle, maxLines = 1)
                }
            } else {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    BasicText("播放列表", style = titleStyle, maxLines = 1)
                    if (count != null) BasicText("$count 首", Modifier.padding(start = 9.dp), style = countStyle, maxLines = 1)
                }
            }
            if (orderMotion != null) {
                QueueOrderSwitch(orderMotion, reducedMotion, ink, compact, onOrderChange)
                if (onLocate != null || onClear != null) Spacer(Modifier.width(5.dp))
            }
            CompositionLocalProvider(LocalPlayerColor provides ink) {
                if (onLocate != null) QueueHeaderButton("定位当前曲目", QueueHeaderIcon.Locate, canLocate, reducedMotion, onLocate)
                if (onClear != null) QueueHeaderButton("清空播放列表", QueueHeaderIcon.Clear, canClear, reducedMotion, onClear)
            }
        }
    }
}

@Composable
private fun QueueOrderSwitch(motion: Transition<Boolean>, reducedMotion: Boolean, ink: Color, compact: Boolean,
    onChange: (Boolean) -> Unit) {
    val position by motion.animateFloat(
        transitionSpec = { if (reducedMotion) snap() else tween(queueOrderMotionMillis, easing = FastOutSlowInEasing) },
        label = "Selected queue order",
    ) { if (it) 1f else 0f }
    PlayerSegmentedSwitch(
        listOf(PlayerSegment(if (compact) "原始" else "原始顺序", "原始顺序"),
            PlayerSegment(if (compact) "实际" else "实际顺序", "实际顺序")),
        if (motion.targetState) 1 else 0, position, ink, Modifier.width(if (compact) 100.dp else 132.dp),
    ) { onChange(it == 1) }
}

private enum class QueueHeaderIcon { Locate, Clear }

@Composable
private fun QueueHeaderButton(label: String, icon: QueueHeaderIcon, enabled: Boolean, reducedMotion: Boolean,
    onClick: () -> Unit) {
    val ink = LocalPlayerColor.current
    PlayerMediaButtonContent(label, 40f, 18f, enabled, reducedMotion, icon = { modifier, alpha ->
        Canvas(modifier.semantics { contentDescription = label }) {
            val color = ink.copy(alpha = alpha)
            val unit = size.width / 18f
            val stroke = 1.45f * unit
            fun line(x: Float, y: Float, endX: Float, endY: Float) =
                drawLine(color, Offset(x * unit, y * unit), Offset(endX * unit, endY * unit), stroke, StrokeCap.Round)
            when (icon) {
                QueueHeaderIcon.Locate -> {
                    drawCircle(color, 5.4f * unit, style = Stroke(stroke))
                    drawCircle(color, 1.4f * unit)
                    line(9f, 1.3f, 9f, 3.6f)
                    line(9f, 14.4f, 9f, 16.7f)
                    line(1.3f, 9f, 3.6f, 9f)
                    line(14.4f, 9f, 16.7f, 9f)
                }
                QueueHeaderIcon.Clear -> {
                    line(2.8f, 4.5f, 15.2f, 4.5f)
                    line(6.8f, 2.1f, 11.2f, 2.1f)
                    val bin = Path().apply {
                        moveTo(4.1f * unit, 4.5f * unit)
                        lineTo(5.3f * unit, 15.6f * unit)
                        lineTo(12.7f * unit, 15.6f * unit)
                        lineTo(13.9f * unit, 4.5f * unit)
                    }
                    drawPath(bin, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    line(7.4f, 7.4f, 7.7f, 12.7f)
                    line(10.6f, 7.4f, 10.3f, 12.7f)
                }
            }
        }
    }, onClick = onClick)
}
