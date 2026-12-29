// SPDX-License-Identifier: AGPL-3.0-only
// Controls and responsive sizes ported from react-full/PrebuiltLyricPlayer and MediaButton,
// revision 832bad5f16ec2a7f96d06707ef927c9a4d3713d3 (SteveXMH and AMLL contributors).
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.util.lerp
import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
internal fun PlayerControls(presentation: LyricsPresentation, style: AmllPlayerStyle, options: RenderOptions,
    modifier: Modifier, onPlayback: () -> PlaybackClock.Sample, onSeek: (Long) -> Unit,
    onTransport: (String) -> Unit, readVolume: () -> Float?, onVolume: (Float) -> Unit,
    readMode: () -> String?, onMode: (String) -> Unit, queue: @Composable (Float, Float) -> Unit = { _, _ -> },
    spectrum: PlayerSpectrumMotion? = null,
    portrait: Float = if (style.vertical) 1f else 0f,
    onToggleTime: (() -> Unit)? = null,
    quality: OriginalAudioQuality? = null,
    dock: StageDock? = null,
    info: @Composable () -> Unit) {
    val readPlayback by rememberUpdatedState(onPlayback)
    val original = options.original
    val dynamic = options.dynamicVolume && !presentation.externalPlayback
    val volumeReader by rememberUpdatedState(readVolume)
    val modeReader by rememberUpdatedState(readMode)
    var playback by remember(presentation.trackKey) { mutableStateOf(readPlayback()) }
    var volume by remember(presentation.externalPlayback) { mutableStateOf(volumeReader()) }
    var mode by remember(presentation.trackKey) { mutableStateOf(modeReader()) }
    var pendingMode by remember(presentation.trackKey) { mutableStateOf<Pair<String, Long>?>(null) }
    val duration = presentation.durationMs.coerceAtLeast(0)
    val seekValue = remember(presentation.trackKey, duration) { PlayerValueHandoff(if (duration > 0) 300f / duration else 0f) }
    val volumeValue = remember(dynamic) { PlayerValueHandoff(.01f) }
    var ordinaryRemaining by remember { mutableStateOf(true) }
    val remaining = original?.remainingTime ?: ordinaryRemaining
    VisiblePlayerEffect(presentation.trackKey, duration, dynamic) {
        while (true) {
            playback = readPlayback()
            volume = volumeReader()
            val reportedMode = modeReader()
            if (pendingMode?.let { it.first == reportedMode || System.nanoTime() >= it.second } == true) pendingMode = null
            mode = pendingMode?.first ?: reportedMode
            seekValue.sample(if (duration > 0) (playback.positionMs.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f)
            volume?.let { volumeValue.sample(it) }
            delay(100)
        }
    }
    val sourcePosition = playback.positionMs.coerceIn(0L, duration)
    val sourceProgress = if (duration > 0) (sourcePosition.toDouble() / duration).toFloat() else 0f
    val resolver = if (original != null) null else remember(presentation.document, presentation.offsetMs, duration) {
        PlayerSeekPreviewResolver(presentation.document, presentation.offsetMs, duration)
    }
    fun preview(fraction: Float, shift: Boolean) = resolver?.resolve(fraction, shift)
        ?: PlayerSeekPreview((fraction.toDouble() * duration).roundToLong(), fraction, null)
    val window = LocalWindowInfo.current
    // Window modifiers also change while the mouse is stationary.
    val draft = seekValue.preview?.let { preview(it, original == null && window.keyboardModifiers.isShiftPressed) }
    val progress = draft?.progress ?: seekValue.committedValue(sourceProgress)
    val uiReducedMotion = !options.effectivePlayerUiMotion
    var progressInterrupted by remember(presentation.trackKey) { mutableStateOf(false) }
    val displayedProgress = rememberDisplayedTrackProgress(presentation.trackKey, progress,
        uiReducedMotion || progressInterrupted)
    val committed = seekValue.committedValue(sourceProgress)
    val position = if (committed == sourceProgress) sourcePosition else (committed.toDouble() * duration).roundToLong()
    val time = playerWholeTime(if (original != null && draft != null) draft.positionMs else position, duration)
    val enabled = presentation.trackKey.isNotBlank()
    val transportEnabled = enabled && presentation.transportAvailable
    BoxWithConstraints(modifier) {
        val baseSize = if (original != null && style.vertical) minOf(maxWidth.value / 3f, style.height * .1f)
            else minOf(maxWidth.value / 5f, lerp(style.coverSize * .18f, style.portraitButton, portrait))
        val buttonSize = (dock?.button ?: baseSize).dp
        val skipIcon = lerp(32f * style.mediaScale, if (style.width <= 480) 64f else 80f, portrait)
        val playIcon = lerp(38f * style.playScale, if (style.width <= 480) 47.5f else 66.5f, portrait)
        val sideIconSize = (buttonSize.value * .66f).coerceIn(32f, 56f)
        val timeline: @Composable () -> Unit = {
            Column {
                key(presentation.trackKey, duration) {
                    PlayerSlider(progress, enabled && duration > 0, "播放进度", uiReducedMotion,
                        gestureKey = presentation.trackKey, stage = options.stage,
                        cancelOnSecondaryPress = original == null, showBubble = original == null,
                        formatValue = { playerTime(draft?.positionMs ?: (it.toDouble() * duration).roundToLong()) },
                        previewText = draft?.lyric,
                        displayedValue = displayedProgress,
                        onPreview = {
                            if (it != null) progressInterrupted = true
                            seekValue.preview = it
                        }, onCommit = { fraction, shift ->
                            val target = preview(fraction, shift)
                            progressInterrupted = true
                            seekValue.submit(target.progress, sourceProgress)
                            onSeek(target.positionMs)
                        })
                }
                Row(Modifier.fillMaxWidth().padding(top = if (style.height > 768) 4.dp else 0.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TimeLabel(formatPlayerSeconds(time.elapsed), time.elapsed, style, uiReducedMotion)
                    if (original != null && this@BoxWithConstraints.maxWidth.value >= 210f)
                        OriginalQualityTag(quality, style.height > 1080)
                    val right = when {
                        duration <= 0 -> "--:--"
                        remaining -> "−${formatPlayerSeconds(time.remaining)}"
                        else -> formatPlayerSeconds(time.total)
                    }
                    TimeLabel(right, if (remaining) -time.remaining else time.total, style, uiReducedMotion,
                        Modifier.clickable(onClick = onToggleTime ?: { ordinaryRemaining = !ordinaryRemaining }))
                }
            }
        }
        val transport: @Composable () -> Unit = {
            if (original != null) {
                OriginalTransport(original, style.vertical, buttonSize.value, playIcon, skipIcon, spectrum,
                    playback.playing == true, transportEnabled, onTransport, mode) { next ->
                    mode = next
                    pendingMode = next to (System.nanoTime() + 2_500_000_000L)
                    onMode(next)
                }
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                PlayerMediaButton("播放模式：${playerModeLabel(mode)}", when (mode) {
                    "Random" -> "shuffle"; "Circle" -> "repeat"; "RepeatOne" -> "repeat-one-active"; else -> "sequence"
                }, buttonSize.value, sideIconSize, mode != null, uiReducedMotion) {
                    val next = when (mode) { "CircleEnd" -> "Circle"; "Circle" -> "RepeatOne"; "RepeatOne" -> "Random"; else -> "CircleEnd" }
                    mode = next
                    pendingMode = next to (System.nanoTime() + 2_500_000_000L)
                    onMode(next)
                }
                PlayerMediaButton("上一首", "icon_rewind", buttonSize.value, skipIcon,
                    transportEnabled, uiReducedMotion, rollDirection = -1) { onTransport("previous") }
                PlayerForwardControls(playback.playing == true, transportEnabled, uiReducedMotion,
                    buttonSize.value, playIcon, skipIcon, onTransport, options.stage) { playback = playback.copy(playing = it) }
                queue(buttonSize.value, sideIconSize)
            }
        }
        val volumeControls: @Composable () -> Unit = {
            if (original?.showVolume != false) volume?.let { reportedVolume ->
                // Spectrum artwork already shows the bands. Dynamic gain still needs its session.
                val railSpectrum = spectrum.takeIf { style.spectrumVolume }
                if ((style.spectrumVolume || dynamic) && spectrum != null) DisposableEffect(spectrum) {
                    spectrum.volumeAttached = true
                    onDispose { spectrum.volumeAttached = false }
                }
                Row(Modifier.fillMaxWidth().padding(top = style.volumeInset.dp), verticalAlignment = Alignment.CenterVertically) {
                    val speakerAlpha = if (LocalImmersiveControlInk.current != null) .85f else .5f
                    PlayerIcon("icon_speaker", null, Modifier.size(24.dp).frostedControl(enabled), speakerAlpha)
                    if (dynamic) {
                        val level = spectrum?.volumeSession?.level?.collectAsState()?.value ?: reportedVolume
                        PlayerSlider(level, enabled, "音量", reducedMotion = false, Modifier.weight(1f),
                            spectrum = railSpectrum, readOnly = true,
                            formatValue = { "${(it * 100).roundToInt()}%" }, onCommit = { _, _ -> })
                    } else key("player-volume") {
                        PlayerSlider(volumeValue.value(reportedVolume), enabled, "音量", uiReducedMotion,
                            Modifier.weight(1f), spectrum = railSpectrum, showBubble = original == null,
                            formatValue = { "${(it * 100).roundToInt()}%" },
                            onPreview = { value ->
                                val previous = volumeValue.preview
                                volumeValue.preview = value
                                if (value != null && value != previous) {
                                    volumeValue.submit(value, reportedVolume)
                                    onVolume(value)
                                }
                            }, onCommit = { value, _ ->
                                if (value != volumeValue.preview) {
                                    volumeValue.submit(value, reportedVolume)
                                    onVolume(value)
                                }
                            })
                    }
                    PlayerIcon("icon_speaker_3", null, Modifier.size(24.dp).frostedControl(enabled), speakerAlpha)
                }
            }
        }
        CompositionLocalProvider(LocalFrostedControls provides options.frostedControls) {
            if (dock != null) dock.Controls(info, timeline, transport, volumeControls)
            else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                info()
                timeline()
                transport()
                volumeControls()
            }
        }
    }
}

@Composable
internal fun PlayerHeaderTransport(presentation: LyricsPresentation, side: Float, reducedMotion: Boolean,
    onPlayback: () -> PlaybackClock.Sample, onTransport: (String) -> Unit) {
    val read by rememberUpdatedState(onPlayback)
    var playing by remember(presentation.trackKey) { mutableStateOf(read().playing == true) }
    VisiblePlayerEffect(presentation.trackKey) {
        while (true) {
            playing = read().playing == true
            delay(100)
        }
    }
    PlayerForwardControls(playing, presentation.trackKey.isNotBlank() && presentation.transportAvailable,
        reducedMotion, side, side * .60f, side, onTransport) { playing = it }
}

@Composable
private fun PlayerForwardControls(playing: Boolean, enabled: Boolean, reducedMotion: Boolean,
    side: Float, playIcon: Float, skipIcon: Float, onTransport: (String) -> Unit,
    stage: PlayerStage = PlayerStage.DEFAULT, setPlaying: (Boolean) -> Unit) {
    StagePlayKey(stage) {
        PlayerMediaButton(if (playing) "暂停" else "播放", if (playing) "icon_pause" else "icon_play",
            side, if (stage == PlayerStage.DEFAULT) playIcon else minOf(playIcon, side * .55f), enabled, reducedMotion) {
            setPlaying(!playing)
            onTransport(if (playing) "pause" else "play")
        }
    }
    PlayerMediaButton("下一首", "icon_forward", side, skipIcon, enabled, reducedMotion, rollDirection = 1) {
        onTransport("next")
    }
}

@Composable
private fun TimeLabel(value: String, seconds: Long, style: AmllPlayerStyle, reducedMotion: Boolean,
    modifier: Modifier = Modifier) {
    val ink = LocalImmersiveControlInk.current
    val textStyle = playerTimeStyle(style.timeSize, LocalPlayerColor.current)
    PlayerClockText(value, seconds, if (ink != null) textStyle.copy(color = Color(ink.secondary)) else textStyle,
        modifier, reducedMotion)
}

internal fun playerTimeStyle(size: Float, color: Color = Color.White) = TextStyle(
    color = color.copy(alpha = .5f), fontSize = size.sp, lineHeight = (size * 1.25f).sp,
)

private fun playerModeLabel(mode: String?) = when (mode) {
    "CircleEnd" -> "顺序播放"; "Circle" -> "列表循环"; "RepeatOne" -> "单曲循环"; "Random" -> "随机播放"; else -> "不可用"
}

internal fun playerTime(milliseconds: Long): String = formatPlayerSeconds(milliseconds.coerceAtLeast(0) / 1000)

private fun formatPlayerSeconds(seconds: Long): String {
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}

@Composable
internal fun PlayerMediaButton(label: String, icon: String, side: Float, iconSize: Float,
    enabled: Boolean = true, reducedMotion: Boolean = false, rollDirection: Int = 0,
    animateTap: Boolean = true, onClick: () -> Unit) {
    PlayerMediaButtonContent(label, side, iconSize, enabled, reducedMotion,
        icon = { modifier, alpha -> PlayerIcon(icon, if (rollDirection == 0) label else null, modifier, alpha) },
        rollDirection = rollDirection, animateTap = animateTap, onClick = onClick)
}

@Composable
internal fun PlayerMediaButtonContent(label: String, side: Float, iconSize: Float, enabled: Boolean, reducedMotion: Boolean,
    icon: @Composable (Modifier, Float) -> Unit, rollDirection: Int = 0, animateTap: Boolean = true, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    val pressed by interactions.collectIsPressedAsState()
    var pull by remember { mutableStateOf<Offset?>(null) }
    val held = pull != null
    val scale by animateFloatAsState(if (animateTap && (pressed || held)) .85f else 1f,
        if (reducedMotion) snap() else spring(.45f, 300f))
    val displacement by animateOffsetAsState(if (reducedMotion) Offset.Zero else pull ?: Offset.Zero,
        if (held || reducedMotion) snap() else spring(dampingRatio = .56f, stiffness = 360f))
    val color = LocalPlayerColor.current
    val badApple = LocalBadApple.current
    val rolls = rollDirection != 0 && enabled && !reducedMotion
    var turns by remember(rolls) { mutableIntStateOf(0) }
    val roll = remember(rolls) { Animatable(0f) }
    LaunchedEffect(turns) {
        if (turns > 0) roll.animateTo(turns.toFloat(), tween(340, easing = FastOutSlowInEasing))
    }
    val description = if (rollDirection == 0) Modifier else Modifier.semantics { contentDescription = label }
    Box(Modifier.size(side.dp).zIndex(if (held) 1f else 0f).then(description)
        .mediaButtonPull(enabled, trackBeforeSlop = animateTap) { pull = it }
        .hoverable(interactions, enabled).clickable(interactionSource = interactions, indication = null,
            enabled = enabled, role = Role.Button, onClickLabel = label, onClick = {
                if (rolls) turns++
                onClick()
            })) {
        // The visual can move beyond the button's original slot while its hit target stays put.
        Box(Modifier.matchParentSize().graphicsLayer {
            translationX = displacement.x
            translationY = displacement.y
        }.then(when {
            !(hovered || pressed || held) -> Modifier
            badApple -> Modifier.border(1.dp, color, CircleShape)
            else -> Modifier.background(color.copy(alpha = .133f), CircleShape)
        }),
            contentAlignment = Alignment.Center) {
            if (rollDirection == 0) {
                icon(Modifier.size(iconSize.dp).graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }.frostedControl(enabled), if (enabled) 1f else .25f)
            } else Box(Modifier.matchParentSize().clipToBounds(), contentAlignment = Alignment.Center) {
                for (copy in 0..1) {
                    icon(Modifier.size(iconSize.dp).graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = (roll.value % 1f - copy) * side.dp.toPx() * rollDirection
                    }.frostedControl(enabled), if (enabled) 1f else .25f)
                }
            }
        }
    }
}

private fun Modifier.mediaButtonPull(
    enabled: Boolean, trackBeforeSlop: Boolean, onPull: (Offset?) -> Unit,
): Modifier = pointerInput(enabled, trackBeforeSlop) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
        val down = awaitFirstDown(pass = PointerEventPass.Initial)
        if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
        val tapSlop = if (down.type == PointerType.Mouse) 5.dp.toPx() else viewConfiguration.touchSlop
        val limit = minOf(size.width, size.height) * .44f
        val reach = limit.coerceAtMost(28.dp.toPx())
        var dragging = false
        onPull(Offset.Zero)
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.singleOrNull { it.id == down.id } ?: break
                if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                val delta = change.position - down.position
                val distance = delta.getDistance()
                // Own a deliberate drag before clickable sees the move or release.
                dragging = dragging || distance > tapSlop
                if (dragging) change.consume()
                if (!change.pressed) break
                if (dragging || trackBeforeSlop) {
                    // The remaining travel shrinks with distance, continuously approaching the limit.
                    onPull(delta * (reach / (reach + distance)))
                }
                if (!dragging && awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == down.id && it.isConsumed }) break
            }
        } finally {
            onPull(null)
        }
    }
}
