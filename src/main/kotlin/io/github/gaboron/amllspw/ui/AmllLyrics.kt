package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import io.github.gaboron.amllspw.timeline.LyricLoop
import io.github.gaboron.amllspw.timeline.LyricTimeline
import io.github.gaboron.amllspw.timeline.FramePlaybackClock
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.timeline.InterludeAnimation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.*

private val lyricLayoutWorker = Dispatchers.Default.limitedParallelism(1)

/** Draws into the host composition. No Swing surface, browser, or additional window is created. */
@Composable
internal fun NativeLyricsSurface(presentation: LyricsPresentation, options: RenderOptions, modifier: Modifier,
    onTime: () -> Long, onSeek: (Long) -> Unit, showSecondary: Boolean,
    onPlaying: () -> Boolean? = { null }, onSeekGeneration: () -> Long = { 0 },
    bottomContent: LyricFooterContent? = null, onPlaybackRate: () -> Float? = { null },
    onPlaybackSample: (() -> PlaybackClock.Sample)? = null,
    alignPosition: Float = .35f, alignAnchor: Float = .35f, foregroundColor: Color? = null,
    horizontalPaddingDp: Float? = null, adaptiveInk: Boolean = false,
    loop: LyricLoop? = null, onLoopPoint: (Int?) -> Unit = {}, hdr: HdrLyricLayer? = null) {
    val measurer = rememberTextMeasurer(cacheSize = 1_024)
    val painter = remember(measurer) { LyricLinePainter(measurer) }
    DisposableEffect(painter) { onDispose { painter.close() } }
    val footerPainter = remember(painter) { LyricFooterPainter(painter.textBlur) }
    val viewportFade = remember { LyricViewportFadeState() }
    DisposableEffect(viewportFade) { onDispose { viewportFade.close() } }
    val footerContent = remember(presentation.document, presentation.footer, bottomContent) {
        bottomContent ?: LyricFooterContent.from(presentation.document, presentation.footer)
    }
    val frames = remember(presentation.trackKey, presentation.document) { LyricFrames() }
    val original = options.original != null
    val viewport = remember(frames, original) { ViewportMotion(frames::wake, original) }
    val pointer = remember(viewport) { LyricPointerState() }
    val camera = remember(viewport, options.orbitLyrics) { if (options.orbitLyrics) LyricOrbit() else null }
    val timeHint = remember(measurer) { LyricTimeHintPainter(measurer) }
    DisposableEffect(timeHint) { onDispose { timeHint.close() } }
    val idleIcon = LocalPlayerIdlePointerIcon.current
    val timeline = remember(presentation.document, original) { LyricTimeline(presentation.document, original) }
    val interlude = remember(presentation.trackKey, presentation.document, presentation.offsetMs) { InterludeAnimation() }
    // The host supplies position/state/rate/generation from one synchronized read.
    // Standalone surfaces can continue to provide the individual callbacks.
    val readPlayback by rememberUpdatedState(onPlaybackSample ?: {
        PlaybackClock.Sample(onTime(), onPlaying(), onSeekGeneration(), onPlaybackRate())
    })
    val seekTo by rememberUpdatedState(onSeek)
    val selectLoop by rememberUpdatedState(onLoopPoint)
    val markerLabels = remember(measurer) {
        listOf("A", "B").map { measurer.measure(it, TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold)) }
    }
    val offsetMs by rememberUpdatedState(presentation.offsetMs)
    val clock = remember(presentation.trackKey, presentation.document, presentation.offsetMs) { FramePlaybackClock() }
    val density = LocalDensity.current
    var frameTime by remember { mutableLongStateOf(0L) }
    VisiblePlayerEffect(frames) {
        frames.wake()
        while (true) {
            frames.awaitPlaybackOrInput { readPlayback() }
            withFrameNanos {
                pointer.expireHover()
                frameTime = it
            }
        }
    }
    val locales = LocalLocaleList.current
    val cache = remember(viewport) { LayoutCache() }
    val lyricColor = foregroundColor ?: if (options.coloredLyrics) Color(presentation.lyricColor) else Color.White
    val glowColor = if (adaptiveInk) lyricColor
        else if (options.coloredLyrics) Color(presentation.lyricGlowColor) else Color.White
    val darkInk = options.rainbowLyrics && adaptiveInk && lyricColor.luminance() < .5f
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val canvasWidth = canvasSize.width.toFloat()
    val originalStep = if (original) (if (canvasWidth <= 1024 * density.density) .8f else 1f) * density.density else null
    val blurScale = when {
        options.stage == PlayerStage.SUNLIT -> .28f
        camera != null || options.stage == PlayerStage.HARBOR -> .45f
        else -> 1f
    }
    val blurLevels = remember(originalStep, blurScale) { LyricBlurLevels(originalStep, blurScale) }
    val layoutWidth = lyricLayoutWidth(canvasWidth, horizontalPaddingDp?.let { it * density.density })
    val requestedFontSize = options.typography.fontSize(canvasWidth / density.density)
    val contentKey = LyricContentKey(options.translation, options.romanization)
    // Compose's desktop font collection and TextMeasurer cache are mutable. Give
    // the worker its own resolver and hand completed paragraphs to the draw pass.
    val layoutDirection = LocalLayoutDirection.current
    val geometry = remember(layoutWidth, requestedFontSize, density, locales, layoutDirection, showSecondary,
        options.typography, options.translationLanguage, options.romanizationFirst,
        options.japaneseRubyMode, original, camera, options.stage) {
        LyricMeasurementSpec(layoutWidth, requestedFontSize, camera)
    }
    LaunchedEffect(cache, geometry, contentKey, footerContent, options.effectiveLyricTransitionMotion) {
        if (canvasWidth <= 0) return@LaunchedEffect
        val previous = cache.layout
        val reusable = previous?.takeIf { it.geometry === geometry }
        if (previous != null && reusable == null) delay(48) // Coalesce consecutive resize events.
        val transition = if (previous == null || !options.effectiveLyricTransitionMotion) LyricContentTransition(options)
            else previous.transition
        val keys = if (previous == null || !options.effectiveLyricTransitionMotion) listOf(contentKey)
            else transition.requiredKeys(previous.key, contentKey)
        val prepared = withContext(lyricLayoutWorker) {
            val layoutMeasurer by lazy {
                TextMeasurer(createFontFamilyResolver(), locales, density, layoutDirection, cacheSize = 128)
            }
            val variants = keys.associateWith { key ->
                reusable?.variants?.get(key) ?: layoutLyrics(presentation.document, layoutMeasurer, geometry.width,
                    geometry.fontSize, showSecondary, key.romanization, key.translation, options.typography,
                    options.translationLanguage, romanizationFirst = options.romanizationFirst,
                    original = original, centered = geometry.orbit != null || options.stage.centered,
                    orbit = geometry.orbit != null, dialogue = options.stage == PlayerStage.COMIC,
                    japaneseRubyMode = options.japaneseRubyMode) { ensureActive() }
            }
            val footer = if (reusable != null && reusable.footerContent == footerContent) reusable.footer
                else layoutLyricFooter(footerContent, layoutMeasurer, geometry.width, geometry.fontSize, options.typography)
            val empty = if (!original && variants.getValue(contentKey).isEmpty())
                layoutMeasurer.measure("暂无可用歌词", options.typography.textStyle(18f)) else null
            PreparedLyricLayout(geometry, transition, contentKey, variants, footerContent, footer, empty)
        }
        ensureActive()
        cache.layout = prepared
        frames.wake()
    }
    val scroll = rememberScrollableState { delta -> viewport.scroll(delta); delta }
    val hovering = pointer.position?.let { point ->
        viewport.hits.any { it.contains(point) || it.marker?.contains(point) == true }
    } == true
    var origin by remember(hdr) { mutableStateOf<IntOffset?>(null) }
    val hdrPosition = if (hdr == null) Modifier else Modifier.onGloballyPositioned { coordinates ->
        val bounds = coordinates.boundsInWindow()
        // Leave transformed or clipped pages to Compose until the full column is visible.
        origin = if (abs(bounds.width - coordinates.size.width) < 1f &&
            abs(bounds.height - coordinates.size.height) < 1f)
            IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) else null
        if (origin == null) hdr.hide()
    }
    DisposableEffect(hdr) { onDispose { hdr?.hide() } }
    Canvas(modifier.fillMaxSize().then(hdrPosition).onSizeChanged { canvasSize = it }.clipToBounds().lyricHover(pointer)
        .pointerHoverIcon(idleIcon ?: if (hovering) PointerIcon.Hand else PointerIcon.Default)
        .then(if (original) Modifier else Modifier.lyricLoopClicks(viewport) { selectLoop(it) })
        .scrollable(scroll, Orientation.Vertical)
        .lyricPointerScroll(scroll)
        .pointerInput(viewport) {
            detectTapGestures(onTap = { point ->
                viewport.hits.firstOrNull { it.contains(point) }?.let {
                    val target = (it.positionMs + offsetMs).coerceAtLeast(0)
                    seekTo(target)
                    viewport.followAfterSeek((target - offsetMs).coerceAtLeast(0))
                }
            }, onDoubleTap = { viewport.follow() })
        }
        .onKeyEvent {
            if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                Key.DirectionDown -> { viewport.scroll(-64f); true }
                Key.DirectionUp -> { viewport.scroll(64f); true }
                Key.PageDown -> { viewport.scroll(-viewport.height * .7f); true }
                Key.PageUp -> { viewport.scroll(viewport.height * .7f); true }
                Key.MoveHome, Key.Escape -> { viewport.follow(); true }
                else -> false
            }
        }.focusable().semantics {
            contentDescription = if (original) "原生 AMLL，点击歌词跳转" else
                "动态歌词，点击歌词跳转，双击回到当前歌词，中键选择循环起止句，左键点击标记取消循环"
            if (!options.hideFooter && footerContent.text.isNotBlank()) text = AnnotatedString(footerContent.text)
            customActions = listOf(CustomAccessibilityAction("回到当前歌词") { viewport.follow(); true })
        }) {
        val nanos = frameTime
        val dt = if (cache.lastFrame == 0L) 0f else ((nanos - cache.lastFrame) / 1e9f).coerceIn(0f, .064f)
        cache.lastFrame = nanos
        val playback = readPlayback()
        val playing = playback.playing
        val hostPosition = clock.sample(playback.positionMs, nanos, playing, playback.seekGeneration, playback.playbackRate)
        val position = (hostPosition - presentation.offsetMs).coerceAtLeast(0)
        val seek = clock.discontinuity
        val layout = cache.layout
        if (layout == null) {
            hdr?.hide()
            viewport.hits = emptyList()
            if (options.background) drawFluidBackground(presentation.palette, 0f)
            return@Canvas
        }
        // Native image caches belong to the draw pass, not the asynchronous layout worker.
        if (cache.paintedGeometry !== layout.geometry) {
            painter.clearTextCache()
            cache.paintedGeometry = layout.geometry
        }
        val fontSize = layout.geometry.fontSize
        // Switch camera and alignment together once the worker has finished centering the lines.
        val orbit = layout.geometry.orbit
        val margin = horizontalPaddingDp?.let { it * density.density } ?: (size.width * .075f)
        val contentTransition = layout.transition
        val target = if (layout.key == contentKey) options else options.copy(
            translation = layout.key.translation, romanization = layout.key.romanization)
        val weights = contentTransition.update(target, dt)
        val layers = weights.map { (key, opacity, layoutWeight, contentWeight) ->
            LyricLayoutLayer(key, opacity, layout.variants.getValue(key), layoutWeight, contentWeight)
        }
        val groups = blendLyricLayouts(layers)
        val layerOptions = layers.map {
            if (it.key.romanization == options.romanization && orbit === camera) options
            else options.copy(romanization = it.key.romanization, orbitLyrics = orbit != null)
        }
        viewport.height = size.height
        val frame = timeline.frame(position)
        interlude.update(frame.interlude, position, dt * 1_000.0, playing, seek)
        val interval = interlude.layoutInterval
        val motions = viewport.update(groups, frame.focus, position, dt, nanos, seek,
            interval?.beforeGroup, interludeSlotHeight(fontSize * density.density, size.height), playing,
            options.hidePassed && playing != false && !viewport.isManual(nanos) && !scroll.isScrollInProgress,
            (!original && !options.effectiveSpring) || options.reducedMotion,
            clock.playbackRate,
            footerHeight = (layout.footer?.height ?: 0f) * contentTransition.footerExpansion,
            endOfLyrics = presentation.document.lines.isNotEmpty() && position >= presentation.document.durationMs,
            footerBlurEnabled = options.effectiveBlur && pointer.position == null,
            alignPosition = alignPosition, alignAnchor = alignAnchor, frame = frame, spring = options.effectiveSpring,
            scrolling = scroll.isScrollInProgress)
        val manual = viewport.isManual(nanos) || scroll.isScrollInProgress
        // Easter egg (3D orbit lyrics) takes priority over low-performance mode and motion toggles.
        orbit?.update(size, alignPosition, dt, playing != false, manual, reduced = false)
        frames.observe(playback, dt, manual || pointer.position != null, options, size, alignPosition, alignAnchor)
        cache.backgroundTime += dt * if (position != cache.backgroundPosition) 1f else 0f
        cache.backgroundPosition = position
        if (options.background) drawFluidBackground(presentation.palette, if (!options.effectiveBackgroundMotion) 0f else cache.backgroundTime)
        val empty = layout.emptyLabel
        if (groups.isEmpty() && !presentation.loading && empty != null) {
            drawText(empty, color = lyricColor.copy(alpha = if (adaptiveInk) 1f else .6f),
                topLeft = Offset((size.width - empty.size.width) / 2, size.height * .35f))
        }
        val hits = mutableListOf<ViewportMotion.Hit>()
        val clearBlur = manual || !options.effectiveBlur || (original && pointer.position != null)
        val blurFocus = if (viewport.footer.focused) groups.size else frame.focus
        painter.beginFrame(options.rainbowLyrics, if (playing == false) 0f else dt, blurLevels)
        val latestActive = frame.highlightedGroups?.lastOrNull() ?: blurFocus
        withLyricViewportFade(original, alignAnchor == 0f, viewportFade) {
            for (index in viewport.drawRange) {
                val group = groups[index]
                val motion = motions[index]
                val y = motion.y.value
                val groupActive = frame.highlightedGroups?.contains(index) ?: group.activeAt(position)
                val distance = abs(index - blurFocus)
                if (y + group.height < -60 || y > size.height + 60) {
                    // Keep a pre-roll band for blur. More distant rows initialize on approach.
                    if (y + group.height >= -size.height && y <= size.height * 2) {
                        motion.voices.forEach { it.blur.update(distance, clearBlur || groupActive, dt) }
                    }
                    continue
                }
                var rowY = y
                val backgroundHeight = group.backgroundHeight
                for ((voiceIndex, row) in group.rows.withIndex()) {
                    val rowHeight = group.rowHeights[voiceIndex]
                    val voice = motion.voices[voiceIndex]
                    val visibility = voice.visibility.value * motion.overflowOpacity
                    if (voice.opacity.value < .001f || visibility < .001f) {
                        voice.blur.update(distance, clearBlur || groupActive, dt)
                        rowY += rowHeight
                        continue
                    }
                    val paintY = rowY + if (row.line.background) motion.backgroundSlide.value.coerceIn(-80f, 0f) / 100 * backgroundHeight else 0f
                    val bounds = Rect(margin - 10, paintY, size.width - margin + 10, paintY + rowHeight)
                    val emphasis = if (orbit == null) 0f else voice.highlight.value * orbit.strength
                    val flight = if (emphasis > .001f) row.orbitLetters?.frame(row, position, emphasis) else null
                    val raised = flight?.raised?.translate(Offset(margin + row.inset, paintY + row.rubyHeight))
                    val projection = orbit?.project(bounds, row.emPx, voice.highlight.value, raised)
                    val screen = projection?.bounds ?: bounds
                    val hover = pointer.position?.let { projection?.contains(it) ?: bounds.contains(it) } == true
                    voice.hover.update(hover, dt)
                    if (originalStep != null) {
                        val depth = if (index < blurFocus) distance + 1 else abs(index - latestActive)
                        val radius = (1 + depth) * originalStep
                        voice.blur.updateRadius(if (clearBlur || groupActive) 0f else radius, dt)
                    } else voice.blur.update(distance, clearBlur || groupActive || hover, dt)
                    // Normalize backing vocals before thresholding so unsung strokes remain visible.
                    val gain = if (options.badApple && row.line.background) 1f / BACKGROUND_VOICE_OPACITY else 1f
                    val rowOpacity = (voice.opacity.value * gain).coerceIn(0f, 1f) * visibility
                    if (flight != null && !row.line.background) {
                        paintLetterEcho(row, flight, screen, rowOpacity, lyricColor, presentation.palette)
                    }
                    val blurRadius = voice.blur.radius * blurScale
                    val hoverAlpha = voice.hover.value * visibility
                    if (projection == null) paintRowHover(bounds, hoverAlpha, pointer.pressed, row.emPx, options.badApple)
                    else if (hoverAlpha > .001f) withTransform({ transform(projection.matrix) }) {
                        paintRowHover(bounds, hoverAlpha, pointer.pressed, row.emPx, options.badApple)
                    }
                    val dial = options.stage == PlayerStage.ORRERY && orbit == null
                    val dialOffset = if (dial) (bounds.center.y / size.height - alignPosition).coerceIn(-.5f, .5f) else 0f
                    val scale = if (!options.effectiveScale) 1f else
                        motion.scale.value * voice.scale.value * motion.overflowScale *
                            (1f - .82f * dialOffset * dialOffset)
                    val pivotX = when {
                        options.stage.centered -> row.main.size.width * .5f
                        dial || row.alignRight -> row.main.size.width.toFloat()
                        else -> 0f
                    }
                    val pivot = Offset(pivotX, rowHeight / 2)
                    val rowViewport = lyricViewportInRow(size, Offset(margin + row.inset, paintY), scale, pivot)
                    val live = hdr?.takeIf { it.available && origin != null && voice.highlight.value > .001f }
                    val bright = live != null && options.brightHdrLyrics
                    drawLyricRow(live, projection?.inkBounds ?: bounds, row.emPx, {
                        if (projection != null) transform(projection.matrix)
                        translate(margin + row.inset, paintY)
                        scale(scale, scale, pivot)
                    }) {
                        val content = lyricRowContent(layers, index, voiceIndex)
                        if (options.stage == PlayerStage.COMIC && !options.badApple && orbit == null) {
                            paintSpeechBubble(row, content, rowHeight, margin, voice.highlight.value, rowOpacity)
                        }
                        with(painter) {
                            paintRow(row, rowHeight, layers.size > 1, lyricColor, glowColor, darkInk && !bright) { ink, glow ->
                                layers.forEachIndexed { layerIndex, layer ->
                                    val layout = layer.groups[index].rows[voiceIndex]
                                    val top = content.baseline - layout.rubyHeight - layout.main.firstBaseline
                                    val viewport = org.jetbrains.skia.Rect.makeLTRB(rowViewport.left, rowViewport.top - top,
                                        rowViewport.right, rowViewport.bottom - top)
                                    translate(top = top) {
                                        paintLine(layout, position, layerOptions[layerIndex],
                                            voice.highlight.value, ink, blurRadius, viewport,
                                            rowOpacity * layer.opacity, glowColor = glow, adaptiveInk = adaptiveInk,
                                            flight = if (flight == null || layout === row) flight
                                                else layout.orbitLetters?.frame(layout, position, emphasis))
                                    }
                                }
                                for (auxiliary in content.auxiliary) {
                                    paintAuxiliary(auxiliary.layout, auxiliary.top, auxiliary.height, row.emPx,
                                        if (original) 0f else voice.highlight.value,
                                        ink, blurRadius, rowViewport, rowOpacity * auxiliary.opacity,
                                        options.usesColoredInk, adaptiveInk)
                                }
                            }
                        }
                    }
                    val marker = loop?.let {
                        paintLoopMarker(it, row, bounds, margin, lyricColor, visibility, markerLabels, pointer.position)
                    }
                    hits += ViewportMotion.Hit(screen, row.line.startMs, row.documentIndex, marker, projection)
                    rowY += rowHeight
                }
            }
            viewport.hits = hits
            with(footerPainter) { paintFooter(layout.footer, viewport.footer, margin, lyricColor, contentTransition.footerVisibility) }
            viewport.interludeY?.let { y ->
                val duet = interval?.beforeGroup?.let { groups.getOrNull(it)?.rows?.firstOrNull()?.line?.duet } == true
                val x = if (duet) size.width - margin - interludeWidth(fontSize * density.density) else margin
                paintInterlude(interlude.snapshot, y, x, fontSize * density.density, hits.map { it.bounds }, !options.effectiveLyricTransitionMotion, lyricColor)
            }
        }
        hdr?.present(origin, size, options)
        if (!original && idleIcon == null) {
            val point = pointer.position
            val hit = pointer.timeHint(hits, nanos)
            if (point != null && hit != null) with(timeHint) {
                paint(point, (hit.positionMs + offsetMs).coerceAtLeast(0), lyricColor)
            }
        }
    }
}

private fun lyricLayoutWidth(canvasWidth: Float, horizontalPaddingPx: Float?) =
    (canvasWidth - 2 * (horizontalPaddingPx ?: (canvasWidth * .075f))).roundToInt().coerceAtLeast(1)

// Identity also tracks the remembered font, locale and density inputs.
private class LyricMeasurementSpec(val width: Int, val fontSize: Float, val orbit: LyricOrbit?)

private class PreparedLyricLayout(
    val geometry: LyricMeasurementSpec,
    val transition: LyricContentTransition,
    val key: LyricContentKey,
    val variants: Map<LyricContentKey, List<GroupLayout>>,
    val footerContent: LyricFooterContent,
    val footer: LyricFooterLayout?,
    val emptyLabel: TextLayoutResult?,
)

private class LayoutCache {
    var layout by mutableStateOf<PreparedLyricLayout?>(null)
    var paintedGeometry: LyricMeasurementSpec? = null
    var lastFrame = 0L
    var backgroundTime = 0f
    var backgroundPosition = 0L
}

/** Host playback is a pull API. While paused, poll it without requesting display frames. */
private class LyricFrames {
    private val input = Channel<Unit>(Channel.CONFLATED)
    private var parked = false
    private var quietSeconds = 0f
    private var sample: PlaybackClock.Sample? = null
    private var style: RenderOptions? = null
    private var viewportSize = Size.Zero
    private var position = 0f
    private var anchor = 0f

    fun wake() {
        quietSeconds = 0f
        if (parked) {
            parked = false
            input.trySend(Unit)
        }
    }

    fun observe(next: PlaybackClock.Sample, dt: Float, interacting: Boolean, options: RenderOptions,
        size: Size, alignPosition: Float, alignAnchor: Float) {
        if (next.playing != false || interacting || next != sample || style != options ||
            size != viewportSize || position != alignPosition || anchor != alignAnchor) {
            wake()
        } else {
            // Allow stagger, springs, footer and hover fades to finish on the animation clock.
            quietSeconds += dt
            val fastSettle = !options.effectiveSpring && !options.effectiveLyricTransitionMotion
            parked = quietSeconds >= (if (fastSettle) .5f else 2.5f)
        }
        sample = next
        style = options
        viewportSize = size
        position = alignPosition
        anchor = alignAnchor
    }

    suspend fun awaitPlaybackOrInput(read: () -> PlaybackClock.Sample) {
        while (parked) {
            withTimeoutOrNull(50L) { input.receive() }
            if (parked && read() != sample) wake()
        }
    }
}
