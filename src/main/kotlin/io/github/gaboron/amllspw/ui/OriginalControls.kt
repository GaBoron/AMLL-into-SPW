// SPDX-License-Identifier: AGPL-3.0-only
// react-full/PrebuiltLyricPlayer (4d8e027), SteveXMH and AMLL contributors.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

// SPW exposes shuffle and repeat as one exclusive mode.
internal fun originalMode(mode: String?, shuffle: Boolean): String = when {
    shuffle -> if (mode == "Random") "CircleEnd" else "Random"
    mode == "Circle" -> "RepeatOne"
    mode == "RepeatOne" -> "CircleEnd"
    else -> "Circle"
}

@Composable
internal fun OriginalTransport(settings: OriginalSettings, portrait: Boolean, side: Float, playSize: Float,
    skipSize: Float, spectrum: PlayerSpectrumMotion?, playing: Boolean, enabled: Boolean,
    transport: (String) -> Unit, mode: String?, onMode: (String) -> Unit) {
    if (settings.controls == OriginalControls.NONE) return
    val interactions = remember { MutableInteractionSource() }
    val hover by interactions.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    var touched by remember { mutableLongStateOf(0L) }
    LaunchedEffect(touched) {
        if (touched != 0L) {
            delay(3000)
            touched = 0L
        }
    }
    val fft = settings.controls == OriginalControls.SPECTRUM
    val visible = !fft || hover || focused || touched != 0L
    val buttons by animateFloatAsState(if (visible) 1f else 0f, tween(160))
    Box(Modifier.fillMaxWidth().height(side.dp).hoverable(interactions)
        .onFocusChanged { focused = it.hasFocus }.focusGroup()
        .pointerInput(fft) {
            if (!fft) return@pointerInput
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press && event.changes.any { it.type != PointerType.Mouse }) {
                        // First tap reveals the buttons without acting on an invisible target.
                        if (touched == 0L && !focused) event.changes.forEach { it.consume() }
                        touched = System.nanoTime()
                    }
                }
            }
        }, contentAlignment = Alignment.Center) {
        if (fft && spectrum != null && buttons < 1f) OriginalSpectrum(spectrum, settings, 1f - buttons)
        Row(Modifier.fillMaxWidth().graphicsLayer { alpha = buttons },
            horizontalArrangement = if (portrait) Arrangement.SpaceEvenly else Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            val small = (side * .61f).coerceAtMost(48f)
            if (!portrait) PlayerMediaButton(if (mode == "Random") "关闭随机" else "随机播放",
                if (mode == "Random") "shuffle-active" else "shuffle", side, small, !mode.isNullOrBlank()) {
                onMode(originalMode(mode, true))
            }
            PlayerMediaButton("上一首", "icon_rewind", side, skipSize, enabled, rollDirection = -1) { transport("previous") }
            PlayerMediaButton(if (playing) "暂停" else "播放", if (playing) "icon_pause" else "icon_play",
                side, playSize, enabled) { transport(if (playing) "pause" else "play") }
            PlayerMediaButton("下一首", "icon_forward", side, skipSize, enabled, rollDirection = 1) { transport("next") }
            if (!portrait) PlayerMediaButton("循环播放", when (mode) {
                "Circle" -> "repeat-active"
                "RepeatOne" -> "repeat-one-active"
                else -> "repeat"
            }, side, small, !mode.isNullOrBlank()) { onMode(originalMode(mode, false)) }
        }
    }
}

/** react-full AudioFFTVisualizer, resampled from SPW's logarithmic 40 Hz–16 kHz bands. */
@Composable
private fun OriginalSpectrum(spectrum: PlayerSpectrumMotion, settings: OriginalSettings, opacity: Float) {
    val range = settings.frequencyRange
    val bins = remember(range, spectrum) {
        fun index(hz: Int) = (ln(hz / 40f) / ln(400f) * (spectrum.bands - 1)).roundToInt()
        index(range.low)..index(range.high)
    }
    val brush = remember { Brush.verticalGradient(listOf(Color.White.copy(.95f), Color.White.copy(.35f))) }
    Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = opacity }) {
        val available = bins.last - bins.first + 1
        val count = minOf(available, (size.width / 8.dp.toPx()).toInt().coerceAtLeast(8))
        val step = size.width / count
        val stroke = minOf(4.dp.toPx(), step * .45f)
        val bottom = size.height - step
        val height = (bottom - step).coerceAtLeast(0f)
        for (i in 0 until count) {
            val bar = if (settings.mirrorSpectrum) (abs((i + .5f) * 2 / count - 1f) * (count - 1)).roundToInt() else i
            var level = 0f
            for (j in bar * available / count until (bar + 1) * available / count)
                level = maxOf(level, spectrum.level(bins.first + j))
            val h = maxOf(stroke * .5f, height * level.pow(1.8f))
            val x = (i + .5f) * step
            drawLine(brush, Offset(x, bottom), Offset(x, bottom - h), stroke, StrokeCap.Round)
        }
    }
}

@Composable
internal fun OriginalBottomControls(style: AmllPlayerStyle, hidden: Boolean, modifier: Modifier,
    queue: @Composable (Float, Float) -> Unit, toggle: () -> Unit) {
    val gap = style.em * if (style.compactControls) 2 else 4
    val side = minOf(style.bottomButton, style.width / 5)
    Row(modifier.fillMaxWidth().padding(horizontal = minOf(gap, style.width * .08f).dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
        // The reference reserves this slot without an AirPlay callback. SPW has no routing API.
        if (!style.vertical) {
            PlayerIcon("airplay", "AirPlay 不可用", Modifier.size(side.dp), .45f)
            Spacer(Modifier.weight(1f))
        }
        PlayerMediaButton(if (hidden) "显示歌词" else "隐藏歌词", if (hidden) "lyrics_off" else "lyrics_on",
            side, side, onClick = toggle)
        if (style.vertical) PlayerIcon("airplay", "AirPlay 不可用", Modifier.size(side.dp), .45f)
        else Spacer(Modifier.width(gap.dp))
        queue(side, side * .64f)
    }
}
