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
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.lerp as lerpRect
import androidx.compose.ui.util.lerp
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
import io.github.gaboron.amllspw.cover.CoverVideoDecoder
import io.github.gaboron.amllspw.cover.compactBackdropWeight
import io.github.gaboron.amllspw.cover.inkLuminance
import io.github.gaboron.amllspw.lyrics.InstrumentalLyrics
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.spectrum.DynamicVolume
import io.github.gaboron.amllspw.spectrum.SpectrumFrame
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PlayerLyricFraming(val position: Float = .35f, val anchor: Float = .35f,
    val fontSize: Int? = null, val color: Color? = null, val horizontalPaddingDp: Float? = null,
    val adaptiveInk: Boolean = false)
internal val LocalPlayerLyricFraming = staticCompositionLocalOf { PlayerLyricFraming() }

private data class SkipIntent(val direction: Int, val requestedAt: Long = System.nanoTime())

internal class PlayerLyricVisibility(private val initiallyHidden: Boolean) {
    val hidden = mutableStateOf(initiallyHidden)
    fun reset() { hidden.value = initiallyHidden }
}

/** A manual toggle lasts until the song or its lyric availability changes. Keep the layout during IO. */
@Composable
internal fun rememberPlayerLyricVisibility(song: LyricsPresentation, options: RenderOptions): PlayerLyricVisibility {
    if (options.stage == PlayerStage.COLLECTION || options.stage == PlayerStage.PEACH)
        return remember(options.stage) { PlayerLyricVisibility(true) }
    if (!options.centerCoverWithoutLyrics) return remember { PlayerLyricVisibility(false) }
    val original = options.original != null
    val previous = remember(original) { mutableStateOf(PlayerLyricVisibility(false)) }
    if (song.loading) return previous.value
    val source = if (original) song.authoredDocument ?: song.document else song.document
    val missing = song.trackKey.isNotEmpty() && remember(source) { InstrumentalLyrics.matches(source) }
    val visibility = remember(original, song.trackKey, missing) { PlayerLyricVisibility(missing) }
    SideEffect { previous.value = visibility }
    return visibility
}

@Composable
internal fun PlayerPage(presentation: LyricsPresentation, options: RenderOptions, modifier: Modifier,
    onPlayback: () -> PlaybackClock.Sample, onSeek: (Long) -> Unit, onTransport: (String) -> Unit, onMore: () -> Unit = {},
    queue: @Composable (Float, Float) -> Unit = { _, _ -> }, readVolume: () -> Float? = { null }, onVolume: (Float) -> Unit = {},
    readMode: () -> String? = { null }, onMode: (String) -> Unit = {},
    pageMenu: (@Composable (Float) -> Unit)? = null, pageExpanded: Boolean = true, autoHidePointer: Boolean = false,
    readSpectrum: () -> SpectrumFrame? = { null }, onSpectrumActive: () -> Unit = {}, onSpectrumIdle: () -> Unit = {},
    dynamicVolume: DynamicVolume? = null,
    cornerControls: (@Composable (Float) -> Unit)? = null, mix: PlayerMix? = null,
    onBackgroundDarkChanged: ((Boolean) -> Unit)? = null,
    coverPreview: CoverPreview = CoverPreview.Unavailable,
    incomingCoverPreview: CoverPreview = CoverPreview.Unavailable,
    lyricsHidden: MutableState<Boolean> = rememberPlayerLyricVisibility(presentation, options).hidden,
    onExitImmersive: () -> Unit = {},
    onOriginalChange: (OriginalSettings?) -> Unit = {},
    onTogether: (() -> Unit)? = null,
    collectionQueue: CollectionQueueSource? = null,
    lyrics: @Composable () -> Unit) {
    val glassPopups = remember(options.original != null) { PlayerGlassPopups() }
    val backdrop = rememberLayerBackdrop()
    if (pageExpanded && !options.badApple) VisiblePlayerEffect(Unit) {
        // Keep optional popup preparation out of the opening transition.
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
    val transport: (String) -> Unit = { command ->
        if (command == "previous" || command == "next")
            skipIntent = SkipIntent(if (command == "previous") -1 else 1)
        transportState.request(command)
        onTransport(command)
    }
    val usedIntent = remember(presentation.trackKey) { skipIntent }
    val coverDirection = remember(presentation.trackKey) {
        usedIntent?.takeIf { System.nanoTime() - it.requestedAt < 2_500_000_000L }?.direction ?: 1
    }
    LaunchedEffect(presentation.trackKey) { if (skipIntent === usedIntent) skipIntent = null }
    val original = options.original
    val minimal = options.immersivePlayer
    val uiReducedMotion = !options.effectivePlayerUiMotion
    val bgReducedMotion = !options.effectiveBackgroundMotion
    val coverReducedMotion = !options.effectiveCoverMotion
    val popupReducedMotion = !options.effectivePopupMotion
    val immersion by animateFloatAsState(if (minimal) 1f else 0f,
        if (uiReducedMotion || !pageExpanded) snap() else tween(480, easing = FastOutSlowInEasing))
    val chromeAlpha = (1f - immersion * 2f).coerceAtLeast(0f)
    val recordBackdrop = !options.badApple && options.effectiveGlassBlur && pageExpanded && glassPopups.active
    val pinnedVolume = options.dynamicVolume && !presentation.externalPlayback
    val volume = dynamicVolume.takeIf { pinnedVolume && presentation.trackKey.isNotBlank() }
    if (original != null) {
        SideEffect { onBackgroundDarkChanged?.invoke(true) }
        val spectrum = rememberPlayerSpectrum(readSpectrum, onSpectrumActive, onSpectrumIdle, pageExpanded,
            original.controls == OriginalControls.SPECTRUM || !original.staticBackground &&
                original.background in listOf(OriginalBackground.MESH, OriginalBackground.TITANIUM),
            volume, presentation.trackKey, onPlayback)
        CompositionLocalProvider(LocalPlayerGlassPopups provides glassPopups, LocalBadApple provides options.badApple,
            LocalPlayerGlassBlur provides options.effectiveGlassBlur) {
            Box(modifier.fillMaxSize().badAppleOutput()) {
                val surface = if (recordBackdrop) Modifier.playerGlassBackdrop(backdrop) else Modifier
                OriginalPlayerPage(presentation, options, surface, coverPreview, coverDirection,
                    onPlayback, onSeek, transport, readVolume, onVolume, readMode, onMode, queue, spectrum,
                    onOriginalChange, pageMenu, onTogether, lyricsHidden, onExitImmersive, immersion, chromeAlpha)
                if (pageExpanded && options.immersivePlayer) ImmersivePlayerHint(uiReducedMotion)
                if (pageExpanded) PlayerGlassPopupHost(glassPopups, backdrop, false)
            }
        }
        return
    }
    val lyricVisibility by animateFloatAsState(if (hiddenLyrics) 0f else 1f,
        if (uiReducedMotion) snap() else tween(560, easing = FastOutSlowInEasing))
    val nativeMix = mix?.takeIf { !coverReducedMotion && it.contains(presentation.trackKey) }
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
        coverReducedMotion || activeMix != null)
    // A sleeve changes only the pixels inside the cover. Use its poster as a theme only if art is absent.
    val themeVideo = video?.takeUnless { it.inSleeve && (presentation.artwork != null || presentation.artworkLoading) }
    val immersive = if (options.immersiveCover)
        rememberPlayerImmersiveArtwork(presentation, activeMix, coverReducedMotion, video, coverPending)
        else PlayerImmersiveArtwork()
    val immersiveLayers = immersive.layers
    val stage = options.stage
    val showsFlow = stage == PlayerStage.DEFAULT && (immersiveLayers.isEmpty() || immersive.reveal?.needsBackground == true)
    val canDisturbFlow = showsFlow && pageExpanded && options.enhancedFlow && !bgReducedMotion
    val flowPointer = if (canDisturbFlow && options.flowMouseDisturbance) remember { ArtworkFlowFluid() } else null
    val flowBass = canDisturbFlow && options.flowBassDisturbance
    val spectrum = rememberPlayerSpectrum(readSpectrum, onSpectrumActive, onSpectrumIdle,
        pageExpanded = pageExpanded, detectBass = flowBass || stage.spectrumArtwork,
        dynamicVolume = volume,
        trackKey = presentation.trackKey, playback = onPlayback)
    val flowInput = if (flowPointer == null) Modifier else Modifier.trackArtworkFlowPointer(flowPointer)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val pointer = rememberPlayerPointerIdle((autoHidePointer || stage == PlayerStage.PEACH) && pageExpanded && !glassPopups.active)
    val pointerIcon = if (autoHidePointer) pointer?.icon else null
    val peachIdle by animateFloatAsState(if (stage == PlayerStage.PEACH && pointer?.hidden == true) 1f else 0f,
        if (uiReducedMotion) snap() else tween(240))
    val pointerModifier = if (pointer == null) Modifier
        else Modifier.trackPlayerPointer(pointer).pointerHoverIcon(pointerIcon ?: PointerIcon.Default,
            overrideDescendants = pointerIcon != null)
    CompositionLocalProvider(LocalPlayerGlassPopups provides glassPopups, LocalBadApple provides options.badApple,
        LocalPlayerGlassBlur provides options.effectiveGlassBlur,
        LocalPlayerIdlePointerIcon provides pointerIcon) {
        Box(modifier.fillMaxSize().badAppleOutput().then(pointerModifier).then(flowInput)) {
            BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
                val preferred = AmllPlayerStyle(maxWidth.value, maxHeight.value,
                    immersive = immersiveLayers.isNotEmpty(), hasCornerControls = cornerControls != null,
                    pinnedVolume = pinnedVolume, spectrumVolume = !stage.spectrumArtwork)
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
                // Animate only the breakpoint. Both endpoints still follow live window resizing.
                val target = if (style.vertical) 1f else 0f
                val portrait by animateFloatAsState(target,
                    if (uiReducedMotion) snap() else tween(420, easing = FastOutSlowInEasing))
                val wide = if (style.vertical && portrait < 1f) style.copy(vertical = false) else style
                val tall = if (!style.vertical && portrait > 0f) style.copy(vertical = true) else style
                fun blend(a: Float, b: Float) = lerp(a, b, portrait)
                val landscape = StageLayout(wide, stage, lyricVisibility)
                val focused = if (immersion > 0f) StageLayout(wide, stage, lyricVisibility, true) else landscape
                val wideCover = lerpRect(landscape.cover, focused.cover, immersion)
                val expandedCover = lerpRect(tall.cover(true), tall.immersivePlayerCover(true), immersion)
                val headerCover = lerpRect(tall.cover(false), tall.immersivePlayerCover(false), immersion)
                val tallCover = lerpRect(expandedCover, headerCover, lyricVisibility)
                val cover = lerpRect(wideCover, tallCover, portrait)
                val collectionSpread = landscape.dock is CollectionLayout && portrait < .5f && immersion < .5f
                if (video != null) {
                    val edge = if (collectionSpread) 0 else CoverVideoDecoder.outputEdge(maxOf(cover.width, cover.height) * density.density)
                    LaunchedEffect(video, edge) {
                        // Keep playing the current stream while the window crosses size tiers.
                        if (video.outputEdge != 0 && video.outputEdge != edge) kotlinx.coroutines.delay(240)
                        video.outputEdge = edge
                    }
                }
                val compact = portrait * lyricVisibility
                val settled = portrait == target && (immersion == 0f || immersion == 1f) &&
                    (lyricVisibility == 0f || lyricVisibility == 1f)
                val palette = if (immersiveLayers.isNotEmpty()) {
                    val centeredInstrumental = if (activeMix == null && immersive.reveal == null && presentation.isInstrumental && options.hidePoetry) {
                        remember(presentation.document, presentation.footer) {
                            LyricFooterContent.from(presentation.document, presentation.footer).sections.isEmpty()
                        }
                    } else false
                    rememberImmersivePlayerPalette(immersiveLayers, style,
                        style.lyricTop, options.coloredLyrics, hasCornerControls = cornerControls != null,
                        reveal = immersive.reveal, lyricsHidden = hiddenLyrics,
                        centeredInstrumental = centeredInstrumental)
                } else null
                val ink = when {
                    options.badApple -> badAppleControls
                    stage != PlayerStage.DEFAULT -> stage.controls
                    else -> palette?.ink ?: rememberFlowInk(presentation, options.coloredLyrics, themeVideo?.accent)
                }
                if (onBackgroundDarkChanged != null) {
                    val darkBackground = inkLuminance(ink.primary) >= .5
                    SideEffect { onBackgroundDarkChanged(darkBackground) }
                }
                val coverSlot = Modifier.offset(cover.left.dp, cover.top.dp).size(cover.width.dp, cover.height.dp).zIndex(1f)
                val mixRight = lerp(style.width - blend(wide.edge, tall.edge),
                    blend(wide.lyricContentLeft - wide.em * 2.5f, headerCover.right), lyricVisibility)
                val toggleLabel = if (hiddenLyrics) "显示歌词" else "隐藏歌词"
                val toggleLyrics = { hiddenLyrics = !hiddenLyrics }
                val exit = onExitImmersive.takeIf { minimal }
                // Sample the artwork in both layouts, keeping controls and lyrics outside the glass.
                Box(Modifier.fillMaxSize().then(
                    if (recordBackdrop) Modifier.playerGlassBackdrop(backdrop) else Modifier)
                    .background(Color.Black)) {
                    if (showsFlow)
                        PlayerBackground(presentation, bgReducedMotion, options.enhancedFlow, flowPointer,
                            spectrum.takeIf { flowBass }, themeVideo?.poster, coverPending, readPlayback)
                    if (palette != null) {
                        // Interpolate the endpoint weights with the same eased progress as the
                        // rectangles. Sampling the moving width would finish the fade too early.
                        fun weight(side: Float) = compactBackdropWeight(side, style.width, style.height)
                        val compactWeight = if (settled) null else blend(weight(wideCover.width),
                            lerp(weight(expandedCover.width), weight(headerCover.width), lyricVisibility))
                        if (immersive.reveal != null) ImmersivePlayerReveal(immersive.reveal, cover, if (minimal) style.immersivePlayerCover(hiddenLyrics) else style.cover(hiddenLyrics),
                            style, settled, palette, lyricVisibility, compactWeight)
                        else ImmersivePlayerBackground(immersiveLayers, cover, palette.tones, palette.toneMask(lyricVisibility),
                            video = video, layoutSettled = settled, compactWeight = compactWeight)
                    }
                    if (stage != PlayerStage.DEFAULT) {
                        StageArtwork(stage, presentation, coverSlot, readPlayback, reducedMotion = false, pageExpanded,
                            video, coverPending, spectrum, toggleLabel, toggleLyrics, exit, collectionSpread)
                    } else if (immersiveLayers.isEmpty()) ImmersiveControlInk(ink) {
                        PlayerArtwork(presentation, coverSlot, viewportHeight = style.height, coverSize = cover.width,
                            onPlayback = readPlayback, reducedMotion = coverReducedMotion, direction = coverDirection,
                            toggleLabel = toggleLabel, onToggleLyrics = toggleLyrics, mix = activeMix.takeUnless { options.immersiveCover },
                            mixOverflow = (mixRight - cover.right).coerceAtLeast(0f), video = video, coverPending = coverPending,
                            sleeveExpansion = (1f - immersion) * (1f - compact), onDoubleClick = exit)
                    }
                }
                val menuSize = blend(wide.menuSize, tall.menuSize)
                val menu: @Composable () -> Unit = {
                    if (pageMenu != null) pageMenu(menuSize)
                    else PlayerMediaButton("更多", "icon_more", menuSize, menuSize * .72f, onClick = onMore)
                }
                if (immersiveLayers.isNotEmpty()) ImmersiveCoverButton(coverSlot, toggleLabel, exit, toggleLyrics)
                Box(Modifier.fillMaxSize().badAppleInk()) {
                    // Fade between the spread-out controls and the portrait stack at the breakpoint.
                    val dock = landscape.dock?.takeIf { portrait < .5f }
                    val dockAlpha = if (dock is PeachLayout) 1f - peachIdle else 1f
                    val controlsAlpha = chromeAlpha * when {
                        landscape.dock == null -> (1f - compact / .72f).coerceAtLeast(0f)
                        dock != null -> 1f - 2f * portrait
                        else -> (2f * portrait - 1f) * (1f - lyricVisibility / .72f).coerceAtLeast(0f)
                    }
                    if (dock is PeachLayout) dock.Labels(title, artist, presentation.album, controlsAlpha)
                    if (controlsAlpha * dockAlpha > 0f) {
                        if (dock is CollectionLayout) dock.Index(presentation, collectionQueue.takeIf { pageExpanded }, controlsAlpha)
                        val bounds = when {
                            dock != null -> landscape.controls
                            landscape.dock != null -> tall.controls(tallCover)
                            else -> lerpRect(landscape.controls, tall.controls(tallCover), portrait)
                        }
                        val infoSize = dock?.titleSize ?: style.infoSize
                        ImmersiveControlInk(ink) {
                            PlayerControls(presentation, style, options,
                                Modifier.offset(bounds.left.dp, bounds.top.dp)
                                    .size(bounds.width.dp, bounds.height.dp).zIndex(1f)
                                    .graphicsLayer { alpha = controlsAlpha * dockAlpha },
                                readPlayback, onSeek, transport, readVolume, onVolume, readMode, onMode,
                                queue = queue, spectrum = spectrum, portrait = portrait, dock = dock,
                                info = {
                                    if (dock is PeachLayout) menu()
                                    else if (dock is CollectionLayout) dock.NowPlaying(title, artist, menu)
                                    else PlayerTrackInfo(presentation, infoSize, uiReducedMotion, coverDirection,
                                        subtleArtist = dock != null, menu = menu)
                                })
                        }
                    }
                    val left = cover.right + tall.headerGap
                    val headerWidth = style.width - tall.edge - left
                    val titleRoom = (headerWidth - 3f * menuSize - 16f) / 32f
                    val headerAlpha = chromeAlpha * ((compact - .5f) * 2f).coerceAtLeast(0f) * titleRoom.coerceIn(0f, 1f)
                    if (headerAlpha > 0f) {
                        Box(Modifier.offset(left.dp, tall.smallHeaderTop.dp)
                            .width(headerWidth.dp).height(tall.smallCover.dp).zIndex(1f)
                            .graphicsLayer { alpha = headerAlpha }, contentAlignment = Alignment.CenterStart) {
                            ImmersiveControlInk(ink) {
                                PlayerTrackInfo(presentation, tall.smallInfoSize, uiReducedMotion, coverDirection) {
                                    PlayerHeaderTransport(presentation, menuSize, uiReducedMotion, readPlayback, transport)
                                    menu()
                                }
                            }
                        }
                    }
                    if (lyricVisibility > .001f) {
                        val area = lerpRect(landscape.lyrics, focused.lyrics, immersion)
                        val tallTop = lerp(tall.lyricTop, tall.immersivePlayerCover(false).bottom + tall.headerGap, immersion)
                        val top = blend(area.top, tallTop)
                        val bottom = blend(area.bottom, lerp(tall.lyricBottom, tall.height, immersion))
                        val height = (bottom - top).coerceAtLeast(1f)
                        val position = blend(lerp(landscape.focus, focused.focus, immersion), .1f)
                        val lyricAlpha = lerp(landscape.dock?.lyricAlpha ?: lyricVisibility, lyricVisibility,
                            maxOf(portrait, immersion))
                        val wideFont = lerp(landscape.fontSize, focused.fontSize, immersion)
                        val fontSize = blend(wideFont, maxOf(style.height * .05f, style.width * .025f, 14f)).toInt()
                        CompositionLocalProvider(LocalHdrVisible provides (pageExpanded && settled && !hiddenLyrics),
                            LocalPlayerLyricFraming provides PlayerLyricFraming(position,
                            blend(.5f, 0f), fontSize, Color(ink.primary),
                            blend(wide.lyricDrawingPadding, tall.lyricDrawingPadding), adaptiveInk = true)) {
                            Box(Modifier.offset(blend(area.left, tall.lyricCanvasLeft).dp, top.dp)
                                .size(blend(area.width, tall.lyricCanvasWidth).coerceAtLeast(1f).dp, height.dp)
                                .graphicsLayer {
                                    alpha = lyricAlpha * lerp((1f - compact * 2f).coerceAtLeast(0f),
                                        (compact * 2f - 1f).coerceAtLeast(0f), portrait)
                                    translationX = (1f - lyricVisibility) * 40.dp.toPx()
                                    scaleX = .97f + .03f * lyricVisibility
                                    scaleY = scaleX
                                }) { lyrics() }
                        }
                    }
                    if (chromeAlpha * dockAlpha > 0f && cornerControls != null) {
                        Box(Modifier.align(Alignment.BottomEnd).padding(end = blend(wide.cornerInset, tall.cornerInset).dp,
                            bottom = blend(wide.cornerBottom, tall.cornerBottom).dp).zIndex(2f)
                            .graphicsLayer { alpha = chromeAlpha * dockAlpha }) {
                            ImmersiveControlInk(ink) { cornerControls(blend(wide.cornerSize, tall.cornerSize)) }
                        }
                    }
                }
            }
            if (pageExpanded && minimal) ImmersivePlayerHint(uiReducedMotion)
            if (pageExpanded) PlayerGlassPopupHost(glassPopups, backdrop, popupReducedMotion)
        }
    }
}

@Composable
private fun BoxScope.ImmersivePlayerHint(reducedMotion: Boolean) {
    val opacity = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (reducedMotion) opacity.snapTo(1f) else opacity.animateTo(1f, tween(180))
        kotlinx.coroutines.delay(2600)
        if (reducedMotion) opacity.snapTo(0f) else opacity.animateTo(0f, tween(240))
    }
    if (opacity.value == 0f) return
    val shape = RoundedCornerShape(24.dp)
    BasicText("双击封面退出沉浸播放页",
        Modifier.align(Alignment.BottomCenter).padding(24.dp)
            .graphicsLayer { alpha = opacity.value }
            .background(Color(0xCC1B1B1F), shape).border(1.dp, Color.White.copy(alpha = .14f), shape)
            .padding(horizontal = 22.dp, vertical = 12.dp),
        style = TextStyle(color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium))
}

@Composable
private fun PlayerTrackInfo(presentation: LyricsPresentation, size: Float, reducedMotion: Boolean, direction: Int,
    subtleArtist: Boolean = false, menu: @Composable () -> Unit) {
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
                @Composable fun Line(text: String, ink: Color, alpha: Float, weight: FontWeight, lineSize: Float = size) {
                    BasicText(text, if (reducedMotion) Modifier else Modifier.basicMarquee(iterations = Int.MAX_VALUE),
                        style = playerInfoStyle(lineSize, ink, alpha, weight), maxLines = 1, softWrap = false)
                }
                Line(displayed.title, color, if (adaptive != null) 1f else .9f, FontWeight.Medium)
                if (subtleArtist) Line(displayed.artist, color, .73f, FontWeight.Normal, size * .84f)
                else Line(displayed.artist, adaptive?.let { Color(it.secondary) } ?: color,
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
