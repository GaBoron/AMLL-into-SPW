// SPDX-License-Identifier: AGPL-3.0-only
// Layout and MusicInfo styles ported from react-full, revision 832bad5f16ec2a7f96d06707ef927c9a4d3713d3.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.github.gaboron.amllspw.cover.inkLuminance
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.spectrum.SpectrumFrame
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PlayerLyricFraming(val position: Float = .35f, val anchor: Float = .35f,
    val fontSize: Int? = null, val color: Color? = null, val horizontalPaddingDp: Float? = null,
    val adaptiveInk: Boolean = false)
internal val LocalPlayerLyricFraming = staticCompositionLocalOf { PlayerLyricFraming() }

private data class SkipIntent(val direction: Int, val requestedAt: Long = System.nanoTime())

@Composable
internal fun PlayerPage(presentation: LyricsPresentation, options: RenderOptions, modifier: Modifier,
    onPlayback: () -> PlaybackClock.Sample, onSeek: (Long) -> Unit, onTransport: (String) -> Unit, onMore: () -> Unit = {},
    queue: @Composable (Float, Float) -> Unit = { _, _ -> }, readVolume: () -> Float? = { null }, onVolume: (Float) -> Unit = {},
    readMode: () -> String? = { null }, onMode: (String) -> Unit = {},
    pageMenu: (@Composable (Float) -> Unit)? = null, pageExpanded: Boolean = true, autoHidePointer: Boolean = false,
    readSpectrum: () -> SpectrumFrame? = { null }, onSpectrumActive: () -> Unit = {}, onSpectrumIdle: () -> Unit = {},
    cornerControls: (@Composable (Float) -> Unit)? = null, mix: PlayerMix? = null,
    onBackgroundDarkChanged: ((Boolean) -> Unit)? = null,
    coverPreview: CoverPreview = CoverPreview.Unavailable,
    incomingCoverPreview: CoverPreview = CoverPreview.Unavailable,
    lyricsHidden: MutableState<Boolean> = remember { mutableStateOf(false) },
    lyrics: @Composable () -> Unit) {
    val glassPopups = remember { PlayerGlassPopups() }
    val backdrop = rememberLayerBackdrop()
    LaunchedEffect(Unit) {
        // Let the opening page draw before preparing the popup renderer on a background thread.
        withFrameNanos { }
        withContext(Dispatchers.Default) { playerGlassWarmup.preload() }
    }
    SideEffect { glassPopups.setPageExpanded(pageExpanded) }
    LaunchedEffect(presentation.trackKey) { glassPopups.dismissForTrackChange() }
    DisposableEffect(glassPopups) { onDispose { glassPopups.clear() } }
    var hiddenLyrics by lyricsHidden
    val transportState = remember { PlayerTransportState() }
    val readPlayback = { transportState.sample(presentation.trackKey, onPlayback()) }
    var skipIntent by remember { mutableStateOf<SkipIntent?>(null) }
    val usedIntent = remember(presentation.trackKey) { skipIntent }
    val coverDirection = remember(presentation.trackKey) {
        usedIntent?.takeIf { System.nanoTime() - it.requestedAt < 2_500_000_000L }?.direction ?: 1
    }
    LaunchedEffect(presentation.trackKey) { if (skipIntent === usedIntent) skipIntent = null }
    val lyricVisibility by animateFloatAsState(if (hiddenLyrics) 0f else 1f,
        if (options.reducedMotion) snap() else tween(560, easing = FastOutSlowInEasing))
    val nativeMix = mix?.takeIf { !options.reducedMotion && it.contains(presentation.trackKey) }
    val selectedCover = when {
        !options.animatedCover -> CoverPreview.Unavailable
        coverPreview == CoverPreview.Loading && incomingCoverPreview is CoverPreview.Ready &&
            nativeMix?.isIncoming(presentation.trackKey) == true && presentation.animatedCover?.submitted == null ->
            incomingCoverPreview
        else -> coverPreview
    }
    val activeMix = if (nativeMix != null && options.animatedCover)
        rememberCoverMix(nativeMix, presentation.trackKey, selectedCover, incomingCoverPreview) else nativeMix
    val coverPending = selectedCover == CoverPreview.Loading
    val video = rememberAnimatedPlayerCover((selectedCover as? CoverPreview.Ready)?.cover,
        options.reducedMotion || activeMix != null, readPlayback)
    // A sleeve changes only the pixels inside the cover. Use its poster as a theme only if art is absent.
    val themeVideo = video?.takeUnless { it.inSleeve && (presentation.artwork != null || presentation.artworkLoading) }
    val immersive = if (options.immersiveCover)
        rememberPlayerImmersiveArtwork(presentation, activeMix, options.reducedMotion, video, coverPending)
        else PlayerImmersiveArtwork()
    val immersiveLayers = immersive.layers
    val showsFlow = immersiveLayers.isEmpty() || immersive.reveal?.needsBackground == true
    val canDisturbFlow = showsFlow && pageExpanded && options.enhancedFlow && !options.reducedMotion
    val flowPointer = if (canDisturbFlow && options.flowMouseDisturbance) remember { ArtworkFlowFluid() } else null
    val flowBass = canDisturbFlow && options.flowBassDisturbance
    val spectrum = rememberPlayerSpectrum(readSpectrum, onSpectrumActive, onSpectrumIdle, detectBass = flowBass)
    val flowInput = if (flowPointer == null) Modifier else Modifier.trackArtworkFlowPointer(flowPointer)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val pointer = rememberPlayerPointerIdle(autoHidePointer && pageExpanded && !glassPopups.active)
    val pointerIcon = pointer?.icon
    val pointerModifier = if (pointer == null) Modifier
        else Modifier.trackPlayerPointer(pointer).pointerHoverIcon(pointerIcon ?: PointerIcon.Default,
            overrideDescendants = pointerIcon != null)
    CompositionLocalProvider(LocalPlayerGlassPopups provides glassPopups,
        LocalPlayerIdlePointerIcon provides pointerIcon) {
        Box(modifier.fillMaxSize().then(pointerModifier).then(flowInput)) {
            BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
                val preferred = AmllPlayerStyle(maxWidth.value, maxHeight.value)
                val title = playerTrackTitle(presentation)
                val artist = playerTrackArtist(presentation)
                val minimumText = remember(measurer, title, artist, preferred.infoSize, preferred.timeSize, density) {
                    val info = measurer.measure(title, playerInfoStyle(preferred.infoSize, Color.White, .9f, FontWeight.Medium),
                        maxLines = 1, softWrap = false).size.height +
                        measurer.measure(artist, playerInfoStyle(preferred.infoSize, Color.White, .45f, FontWeight.Normal),
                            maxLines = 1, softWrap = false).size.height
                    val time = measurer.measure("−0:00", playerTimeStyle(preferred.timeSize), maxLines = 1).size.height
                    info / density.density to time / density.density
                }
                val style = preferred.copy(infoTextHeight = minimumText.first, timeTextHeight = minimumText.second)
                val shown = style.cover(false)
                val hidden = style.cover(true)
                val movement = 1f - lyricVisibility
                fun blend(a: Float, b: Float) = a + (b - a) * movement
                val cover = Rect(blend(shown.left, hidden.left), blend(shown.top, hidden.top),
                    blend(shown.right, hidden.right), blend(shown.bottom, hidden.bottom))
                val controlsTop = if (style.vertical) cover.bottom + style.em else style.controlsTop
                val lyricTop = if (style.vertical) style.lyricTop else maxOf(30f, style.coverTop - style.height * .04f)
                val settledCover = if (hiddenLyrics) hidden else shown
                val palette = if (immersiveLayers.isNotEmpty()) {
                    val centeredInstrumental = if (activeMix == null && immersive.reveal == null && presentation.isInstrumental && options.hidePoetry) {
                        remember(presentation.document, presentation.footer) {
                            LyricFooterContent.from(presentation.document, presentation.footer).sections.isEmpty()
                        }
                    } else false
                    rememberImmersivePlayerPalette(immersiveLayers, style,
                        lyricTop, options.coloredLyrics, hasCornerControls = cornerControls != null,
                        reveal = immersive.reveal, lyricsHidden = hiddenLyrics,
                        centeredInstrumental = centeredInstrumental)
                } else null
                val ink = palette?.ink ?: rememberFlowInk(presentation, options.coloredLyrics, themeVideo?.accent)
                if (onBackgroundDarkChanged != null) {
                    val darkBackground = inkLuminance(ink.primary) >= .5
                    SideEffect { onBackgroundDarkChanged(darkBackground) }
                }
                Box(Modifier.fillMaxSize().then(
                    if (glassPopups.active && pageExpanded) Modifier.playerGlassBackdrop(backdrop) else Modifier)
                    .background(Color.Black)) {
                    if (showsFlow)
                        PlayerBackground(presentation, options.reducedMotion, options.enhancedFlow, flowPointer,
                            spectrum.takeIf { flowBass }, themeVideo?.poster, coverPending, readPlayback)
                    if (palette != null) {
                        if (immersive.reveal != null) ImmersivePlayerReveal(immersive.reveal, cover, settledCover, style,
                            lyricVisibility <= .001f || lyricVisibility >= .999f, palette, lyricVisibility)
                        else ImmersivePlayerBackground(immersiveLayers, cover, palette.tones, palette.toneMask(lyricVisibility),
                            video = video, layoutSettled = lyricVisibility == 0f || lyricVisibility == 1f)
                    }
                }
                val menu: @Composable () -> Unit = {
                    if (pageMenu != null) pageMenu(style.menuSize)
                    else PlayerMediaButton("更多", "icon_more", style.menuSize, style.menuSize * .72f, onClick = onMore)
                }
                val coverSlot = Modifier.offset(cover.left.dp, cover.top.dp).size(cover.width.dp).zIndex(1f)
                val mixRight = blend(
                    if (style.vertical) shown.right else style.lyricContentLeft - style.em * 2.5f,
                    style.width - style.edge,
                )
                val toggleLabel = if (hiddenLyrics) "显示歌词" else "隐藏歌词"
                val toggleLyrics = { hiddenLyrics = !hiddenLyrics }
                if (immersiveLayers.isNotEmpty()) ImmersiveCoverButton(coverSlot, toggleLabel, toggleLyrics)
                else ImmersiveControlInk(ink) {
                    PlayerArtwork(presentation, coverSlot, viewportHeight = style.height, coverSize = cover.width,
                        onPlayback = readPlayback, reducedMotion = options.reducedMotion, direction = coverDirection,
                        toggleLabel = toggleLabel, onToggleLyrics = toggleLyrics, mix = activeMix.takeUnless { options.immersiveCover },
                        mixOverflow = (mixRight - cover.right).coerceAtLeast(0f), video = video, coverPending = coverPending)
                }
                if (!style.vertical || movement > .001f) {
                    val controlsWidth = if (style.vertical) style.width - style.edge * 2f else style.coverSize
                    val controlsHeight = if (style.vertical) (style.height - controlsTop - 24f).coerceAtLeast(style.verticalControlsHeight)
                        else style.controlsHeight
                    ImmersiveControlInk(ink) {
                        PlayerControls(presentation, style, options,
                            Modifier.offset((if (style.vertical) style.edge else cover.left).dp, controlsTop.dp)
                                .size(controlsWidth.dp, controlsHeight.dp)
                                .zIndex(1f)
                                .graphicsLayer { alpha = if (style.vertical) movement else 1f },
                            readPlayback, onSeek, { command ->
                                if (command == "previous" || command == "next")
                                    skipIntent = SkipIntent(if (command == "previous") -1 else 1)
                                transportState.request(command)
                                onTransport(command)
                            }, readVolume, onVolume, readMode, onMode, queue = queue, spectrum = spectrum,
                            info = { PlayerTrackInfo(presentation, style.infoSize, options.reducedMotion, coverDirection, menu) })
                    }
                }
                if (style.vertical && lyricVisibility > .001f) {
                    Row(Modifier.offset(style.edge.dp, style.smallHeaderTop.dp).width((style.width - style.edge * 2).dp)
                        .height(style.smallCover.dp).zIndex(1f).graphicsLayer { alpha = lyricVisibility },
                        verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.width((style.smallCover + style.em).dp))
                        Box(Modifier.weight(1f)) {
                            ImmersiveControlInk(ink) {
                                PlayerTrackInfo(presentation, style.smallInfoSize, options.reducedMotion, coverDirection, menu)
                            }
                        }
                    }
                }
                if (lyricVisibility > .001f) {
                    val top = lyricTop
                    val height = style.height - top - if (style.vertical) 0f else 48f
                    val position = if (style.vertical) .1f else ((style.coverCenter - top) / height).coerceIn(0f, 1f)
                    val fontSize = maxOf(style.height * .05f, style.width * .025f, 14f).toInt()
                    CompositionLocalProvider(LocalPlayerLyricFraming provides PlayerLyricFraming(position,
                        if (style.vertical) 0f else .5f, fontSize, Color(ink.primary),
                        style.lyricDrawingPadding, adaptiveInk = true)) {
                        Box(Modifier.offset(style.lyricCanvasLeft.dp, top.dp).size(style.lyricCanvasWidth.dp, height.dp)
                            .graphicsLayer {
                                alpha = lyricVisibility
                                translationX = (1f - lyricVisibility) * 40.dp.toPx()
                                scaleX = .97f + .03f * lyricVisibility
                                scaleY = scaleX
                            }) { lyrics() }
                    }
                }
                if (cornerControls != null) {
                    Box(Modifier.align(Alignment.BottomEnd).padding(end = (style.em * 2).dp, bottom = 16.dp).zIndex(2f)) {
                        ImmersiveControlInk(ink) { cornerControls(40f) }
                    }
                }
            }
            if (pageExpanded) PlayerGlassPopupHost(glassPopups, backdrop, options.reducedMotion)
        }
    }
}

@Composable
private fun PlayerTrackInfo(presentation: LyricsPresentation, size: Float, reducedMotion: Boolean, direction: Int,
    menu: @Composable () -> Unit) {
    val color = LocalPlayerColor.current
    val adaptive = LocalImmersiveControlInk.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val trackDirection = remember(presentation.trackKey) { direction }
        val info = TrackInfo(presentation.trackKey, playerTrackTitle(presentation), playerTrackArtist(presentation), trackDirection)
        AnimatedContent(info, Modifier.weight(1f).clipToBounds(), contentKey = { it.key }, transitionSpec = {
            if (reducedMotion) fadeIn(snap()) togetherWith fadeOut(snap())
            else {
                val travel = targetState.direction
                val incoming = slideInHorizontally(tween(320)) { it / 4 * travel } + fadeIn(tween(240))
                val outgoing = slideOutHorizontally(tween(270)) { -it / 4 * travel } + fadeOut(tween(190))
                incoming togetherWith outgoing
            }
        }, label = "track information") { displayed ->
            Column(Modifier.fillMaxWidth()) {
                @Composable fun Line(text: String, ink: Color, alpha: Float, weight: FontWeight) {
                    BasicText(text, if (reducedMotion) Modifier else Modifier.basicMarquee(iterations = Int.MAX_VALUE),
                        style = playerInfoStyle(size, ink, alpha, weight), maxLines = 1, softWrap = false)
                }
                Line(displayed.title, color, if (adaptive != null) 1f else .9f, FontWeight.Medium)
                Line(displayed.artist, adaptive?.let { Color(it.secondary) } ?: color,
                    if (adaptive != null) 1f else .45f, FontWeight.Normal)
            }
        }
        Spacer(Modifier.width(16.dp))
        menu()
    }
}

private data class TrackInfo(val key: String, val title: String, val artist: String, val direction: Int)

private fun playerTrackTitle(presentation: LyricsPresentation) = presentation.title.ifBlank {
    if (presentation.trackKey.isBlank()) "尚未播放" else "未知曲目"
}

private fun playerTrackArtist(presentation: LyricsPresentation) = presentation.artist.ifBlank {
    if (presentation.trackKey.isBlank()) "从曲库选择歌曲" else "未知艺术家"
}

private fun playerInfoStyle(size: Float, color: Color, alpha: Float, weight: FontWeight) = TextStyle(
    color = color.copy(alpha = alpha), fontSize = size.sp,
    lineHeight = (size * 1.25f).sp, fontWeight = weight, letterSpacing = .4.sp,
)
