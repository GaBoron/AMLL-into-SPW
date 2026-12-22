package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.telemetry.*

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.cover.ImmersiveBackdropPlate
import io.github.gaboron.amllspw.cover.ImmersiveCover
import io.github.gaboron.amllspw.cover.ImmersiveBackdropSamples
import io.github.gaboron.amllspw.cover.ImmersiveBackdropTone
import io.github.gaboron.amllspw.cover.ImmersiveCoverRenderer
import io.github.gaboron.amllspw.cover.ImmersiveInk
import io.github.gaboron.amllspw.cover.ImmersiveToneMask
import io.github.gaboron.amllspw.cover.ImmersiveRevealMask
import io.github.gaboron.amllspw.cover.ImmersiveRevealInkTone
import io.github.gaboron.amllspw.cover.ImmersiveRevealRenderer
import io.github.gaboron.amllspw.cover.blendImmersiveColors
import io.github.gaboron.amllspw.cover.immersiveInkFamilies
import io.github.gaboron.amllspw.cover.immersivePagePalette
import io.github.gaboron.amllspw.cover.immersiveRevealTextureShader
import io.github.gaboron.amllspw.cover.prepareImmersiveCover
import io.github.gaboron.amllspw.cover.rasterizeImmersiveReveal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.Shader
import kotlin.math.roundToInt

internal data class ImmersiveArtwork(val effect: RuntimeEffect, val cover: ImmersiveCover, val accent: Int)
internal data class ImmersiveArtworkLayer(val artwork: ImmersiveArtwork, val weight: Float)
internal data class ImmersivePlayerPalette(val ink: ImmersiveInk, val tones: List<ImmersiveBackdropTone?>,
    val revealInkTone: ImmersiveRevealInkTone? = null, val textRegions: List<Rect>,
    val shownRegions: List<Rect>, val hiddenRegions: List<Rect>) {
    // Use the same continuous progress as the cover geometry, including a reversed click.
    fun toneMask(lyricVisibility: Float): ImmersiveToneMask = when {
        lyricVisibility >= 1f -> ImmersiveToneMask(shownRegions)
        lyricVisibility <= 0f -> ImmersiveToneMask(hiddenRegions)
        else -> ImmersiveToneMask(shownRegions, hiddenRegions, 1f - lyricVisibility)
    }
}
internal data class ImmersiveArtworkReveal(val outgoing: ImmersiveArtwork?, val incoming: ImmersiveArtwork?,
    val progress: Float, val textures: ImmersiveRevealReadiness) {
    val needsBackground: Boolean get() = outgoing == null || incoming == null
}

internal class ImmersiveRevealReadiness {
    var ready by mutableStateOf(false)
        private set
    var spatial by mutableStateOf(false)
        private set

    fun prepared(spatial: Boolean = true) {
        this.spatial = spatial
        ready = true
    }
}

internal data class PlayerImmersiveArtwork(val layers: List<ImmersiveArtworkLayer> = emptyList(),
    val reveal: ImmersiveArtworkReveal? = null)

private fun settledArtwork(artwork: ImmersiveArtwork?) =
    PlayerImmersiveArtwork(listOfNotNull(artwork?.let { ImmersiveArtworkLayer(it, 1f) }))

private data class ImmersiveArtworkColors(
    val rasters: List<ImmersiveBackdropSamples?>, val surroundings: IntArray,
    val tone: ImmersiveBackdropTone?,
)

private data class ImmersivePaletteLayout(val anchor: Rect, val regions: List<Rect>, val rails: Rect?)

internal val LocalImmersiveControlInk = staticCompositionLocalOf<ImmersiveInk?> { null }

@Composable
internal fun ImmersiveControlInk(ink: ImmersiveInk, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPlayerColor provides Color(ink.primary), LocalImmersiveControlInk provides ink, content = content)
}

@Composable
internal fun rememberImmersivePlayerPalette(layers: List<ImmersiveArtworkLayer>, style: AmllPlayerStyle,
    lyricTop: Float, colored: Boolean, hasCornerControls: Boolean = false,
    reveal: ImmersiveArtworkReveal? = null, lyricsHidden: Boolean = false,
    centeredInstrumental: Boolean = false): ImmersivePlayerPalette {
    // Inverting the ink per pixel needs neither backdrop samples nor a contrast adjustment.
    if (LocalBadApple.current) return remember(layers.size) {
        ImmersivePlayerPalette(badAppleControls, List(layers.size) { null },
            textRegions = emptyList(), shownRegions = emptyList(), hiddenRegions = emptyList())
    }
    val density = LocalDensity.current.density
    // A cover owns its page ink and tone across the lyric toggle. Sample each layout
    // against its own cover position so the artwork is only counted beneath real content.
    val layouts = remember(style, lyricTop, density, hasCornerControls, centeredInstrumental) {
        fun bounds(left: Float, top: Float, right: Float, bottom: Float) =
            Rect(left * density, top * density, right * density, bottom * density)
        val lyricBottom = style.lyricBottom
        val lyricHeight = lyricBottom - lyricTop
        val lyricWidth = style.lyricContentRight - style.lyricContentLeft
        val lyrics = if (centeredInstrumental) bounds(style.lyricContentLeft + lyricWidth * .21f,
            lyricTop + lyricHeight * .36f, style.lyricContentRight - lyricWidth * .21f, lyricBottom - lyricHeight * .36f)
        else bounds(style.lyricContentLeft, lyricTop, style.lyricContentRight, lyricBottom)
        val cornerRight = style.width - style.cornerInset
        val cornerBottom = style.height - style.cornerBottom
        listOf(false, true).map { hidden ->
            val cover = style.cover(hidden)
            val controls = if (style.vertical && !hidden) {
                bounds(style.edge + style.smallCover + style.headerGap, style.smallHeaderTop,
                    style.width - style.edge, style.smallHeaderTop + style.smallCover)
            } else style.controls(cover).let { bounds(it.left, it.top, it.right, it.bottom) }
            val regions = buildList {
                if (!hidden) add(lyrics)
                add(controls)
                if (hasCornerControls) add(bounds(cornerRight - style.cornerSize, cornerBottom - style.cornerSize,
                    cornerRight, cornerBottom))
            }
            val rails = if (!style.vertical || hidden)
                Rect(controls.left, controls.top + controls.height * .27f, controls.right, controls.bottom) else null
            ImmersivePaletteLayout(bounds(cover.left, cover.top, cover.right, cover.bottom), regions, rails)
        }
    }
    fun regionColors(rasters: List<ImmersiveBackdropSamples?>): List<IntArray>? =
        if (rasters.any { it == null }) null else layouts.flatMapIndexed { index, layout ->
            val raster = checkNotNull(rasters[index])
            layout.regions.map(raster::colors)
        }
    val samples = layers.map { layer ->
        val artwork = layer.artwork
        key(artwork) {
            remember(artwork, layouts, style.width, style.height, density, colored) {
                fun sample(tone: ImmersiveBackdropTone? = null) =
                    layouts.map { layout ->
                        if (style.width > 0f && style.height > 0f) runCatching {
                            ImmersiveBackdropSamples.render(artwork.effect, artwork.cover, style.width * density,
                                style.height * density, layout.anchor, tone, textRegions = layout.regions)
                        }.getOrNull() else null
                    }
                val sampled = sample()
                val surroundings = artwork.cover.surroundings.toIntArray()
                val families = if (colored) immersiveInkFamilies(artwork.accent, surroundings) else emptyList()
                // Hold each artwork's tone mapping steady while the reveal boundary moves.
                val tone = immersivePagePalette(regionColors(sampled) ?: listOf(surroundings), families,
                    toneGuide = surroundings).backdropTone
                val displayed = if (tone == null) sampled else sample(tone)
                val corrected = if (tone == null) surroundings else IntArray(surroundings.size) { tone.color(surroundings[it]) }
                ImmersiveArtworkColors(displayed, corrected, tone)
            }
        }
    }
    // Re-evaluate contrast at sampled progress steps while the GPU animates independent frames.
    val contrastProgress = reveal?.progress?.let { (it * 32f).roundToInt() / 32f }
    val usesSpatialReveal = reveal?.textures?.spatial == true
    val opacityWeights = if (contrastProgress != null && layers.size == 2)
        listOf(1f - contrastProgress, contrastProgress) else layers.map { it.weight }
    return remember(samples, opacityWeights, colored, contrastProgress, usesSpatialReveal, lyricsHidden) {
        val index = if (lyricsHidden) 1 else 0
        val layout = layouts[index]
        val rasters = samples.map { it.rasters[index] }
        val mask = contrastProgress?.takeIf { usesSpatialReveal && rasters.size == 2 && rasters.none { it == null } }
            ?.let { ImmersiveRevealMask(style.width * density, style.height * density, it) }
        val weights = if (mask != null) {
            val exposed = layout.regions.map { mask.incomingWeight(it.center.x, it.center.y) }.average().toFloat()
            listOf(1f - exposed, exposed)
        } else opacityWeights
        fun colors(region: Rect): IntArray? {
            if (rasters.any { it == null }) return null
            val ready = rasters.filterNotNull()
            return if (mask != null) ready[0].revealColors(region, ready[1], mask)
                else blendImmersiveColors(ready.map { it.colors(region) }, weights)
        }
        val surroundings = layers.map { it.artwork.cover.surroundings.toIntArray() }
        val blended = layout.regions.mapNotNull(::colors).ifEmpty {
            listOf(blendImmersiveColors(samples.map { it.surroundings }, weights))
        }
        val accent = blendImmersiveColors(layers.map { intArrayOf(it.artwork.accent) }, weights).single()
        val families = if (colored) immersiveInkFamilies(accent, blendImmersiveColors(surroundings, weights)) else emptyList()
        val page = immersivePagePalette(blended, families, adjustBackdrop = mask != null,
            railBackdrop = layout.rails?.let(::colors))
        ImmersivePlayerPalette(page.ink, samples.map { it.tone },
            page.backdropTone?.let { ImmersiveRevealInkTone(it, layout.regions) }, layout.regions,
            layouts[0].regions, layouts[1].regions)
    }
}

internal val immersivePlayerShader = PlayerRenderResource(ImmersiveCoverRenderer::makeEffect)
internal val immersiveRevealShader = PlayerRenderResource(ImmersiveRevealRenderer::makeEffect)

@Composable
internal fun rememberPlayerImmersiveArtwork(presentation: LyricsPresentation, mix: PlayerMix?,
    reducedMotion: Boolean, video: AnimatedPlayerCover? = null, coverPending: Boolean = false): PlayerImmersiveArtwork {
    val effect = immersivePlayerShader.rememberValue() ?: return PlayerImmersiveArtwork()
    val cache = remember { LinkedHashMap<ImageBitmap, ImmersiveCover?>(4, .75f, true) }
    val source = when {
        video != null -> MixArtwork(video.poster, video.accent, moving = true)
        coverPending || presentation.artworkLoading -> null
        else -> MixArtwork(presentation.artwork, presentation.lyricGlowColor)
    }
    val current = rememberPreparedArtwork(source, effect, cache)?.artwork
    var lastMix by remember { mutableStateOf<PlayerMix?>(null) }
    // The audio event can expire before Compose renders a frame for the finish.
    // Once playback is on the incoming track, complete the last observed sweep.
    val active = if (reducedMotion) null else mix ?: lastMix?.takeIf {
        it.isIncoming(presentation.trackKey) || it.phase == MixPhase.Finished && it.contains(presentation.trackKey)
    }?.copy(phase = MixPhase.Finished)
    SideEffect {
        if (active == null) lastMix = null else if (mix != null) lastMix = mix
    }
    if (active == null) return PlayerImmersiveArtwork(
        if (current != null) rememberImmersiveArtworkLayers(current, reducedMotion) else emptyList(),
    )
    return key(active.sequence) {
        val alreadyFinished = remember {
            active.phase == MixPhase.Finished && current == null && active.isIncoming(presentation.trackKey)
        }
        val held = remember { current }
        val outgoing = rememberPreparedArtwork(active.outgoingArtwork, effect, cache)
        val incomingInput = active.incomingArtwork ?: source?.takeIf { active.isIncoming(presentation.trackKey) }
        val incoming = rememberPreparedArtwork(incomingInput, effect, cache)
        val old = held?.takeUnless { it.cover.original === incomingInput?.image } ?: outgoing?.artwork
        if (incoming == null || incoming.input != incomingInput ||
            held == null && outgoing?.input != active.outgoingArtwork) {
            settledArtwork(old)
        } else {
            val new = incoming.artwork
            val textures = remember(old, new) { ImmersiveRevealReadiness() }
            val progress by rememberImmersiveMixProgress(active, textures.ready)
            when {
                alreadyFinished || progress >= 1f -> {
                    if (mix == null && (new == null || current?.cover?.original === new.cover.original)) {
                        SideEffect { lastMix = null }
                    }
                    settledArtwork(new)
                }
                old == null && new == null -> PlayerImmersiveArtwork()
                old != null && new != null && old.cover === new.cover ->
                    settledArtwork(if (presentation.trackKey == active.outgoingKey) old else new)
                else -> PlayerImmersiveArtwork(
                    listOfNotNull(old?.let { ImmersiveArtworkLayer(it, if (new == null) 1f else 1f - progress) },
                        new?.let { ImmersiveArtworkLayer(it, if (old == null) 1f else progress) }),
                    ImmersiveArtworkReveal(old, new, progress, textures),
                )
            }
        }
    }
}

@Composable
internal fun ImmersivePlayerReveal(reveal: ImmersiveArtworkReveal, anchor: Rect, settledAnchor: Rect,
    style: AmllPlayerStyle, layoutSettled: Boolean, palette: ImmersivePlayerPalette, lyricVisibility: Float,
    compactWeight: Float? = null) {
    val density = LocalDensity.current.density
    val width = style.width * density
    val height = style.height * density
    val bounds = remember(settledAnchor, density) {
        SkiaRect.makeLTRB(settledAnchor.left * density, settledAnchor.top * density,
            settledAnchor.right * density, settledAnchor.bottom * density)
    }
    val old = reveal.outgoing
    val new = reveal.incoming
    val oldTone = old?.let { palette.tones.firstOrNull() }
    val newTone = new?.let { palette.tones.lastOrNull() }
    val textRegions = palette.textRegions
    val revealEffect = immersiveRevealShader.rememberValue()
    val transition = remember(revealEffect) { revealEffect?.let(::ImmersiveRevealRenderer) }
    DisposableEffect(transition) { onDispose { transition?.close() } }
    var textures by remember(old, new, width, height, bounds, oldTone, newTone, textRegions) {
        mutableStateOf<Pair<ImageBitmap?, ImageBitmap?>?>(null)
    }
    LaunchedEffect(transition, old, new, width, height, bounds, oldTone, newTone, textRegions) {
        val effect = (old ?: new)?.effect ?: return@LaunchedEffect
        if (width <= 0f || height <= 0f) return@LaunchedEffect
        if (transition == null) {
            delay(160)
            reveal.textures.prepared(spatial = false)
            return@LaunchedEffect
        }
        delay(48) // Coalesce viewport changes before allocating the plates.
        textures = try {
            withContext(Dispatchers.Default) {
                rasterizeImmersiveReveal(effect, old?.cover, new?.cover, width, height, bounds, oldTone, newTone, textRegions) { ensureActive() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AmllLog.warn("沉浸封面过渡预渲染失败", failure)
            reveal.textures.prepared(spatial = false)
            null
        }
    }
    val ready = textures
    val shaders = if (transition != null && ready != null && layoutSettled) remember(ready, width, height) {
        runCatching { ImmersiveRevealShaders(ready.first, ready.second, width, height) }.onFailure {
            AmllLog.warn("沉浸封面过渡贴图不可用", it)
        }.getOrNull()
    } else null
    DisposableEffect(shaders) { onDispose { shaders?.close() } }
    if (transition == null || shaders == null) {
        // During a layout move the prerendered plates may be unavailable. Keep the
        // live cover anchored and advance with the mix clock until the plates are ready.
        val incoming = reveal.progress.coerceIn(0f, 1f)
        if (ready != null || reveal.textures.ready) SideEffect { reveal.textures.prepared(spatial = false) }
        val visible = listOfNotNull(
            old?.takeIf { incoming < 1f }?.let { ImmersiveArtworkLayer(it, 1f - incoming) to oldTone },
            new?.takeIf { incoming > 0f }?.let { ImmersiveArtworkLayer(it, incoming) to newTone },
        )
        if (visible.isNotEmpty()) ImmersivePlayerBackground(visible.map { it.first }, anchor,
            visible.map { it.second }, palette.toneMask(lyricVisibility),
            coverage = visible.sumOf { it.first.weight.toDouble() }.toFloat(), layoutSettled = layoutSettled,
            compactWeight = compactWeight)
        return
    }
    SideEffect { reveal.textures.prepared() }
    Canvas(Modifier.fillMaxSize()) {
        drawIntoCanvas {
            transition.draw(it.skiaCanvas, size.width, size.height, reveal.progress,
                shaders.oldArtwork, shaders.newArtwork, palette.revealInkTone)
        }
    }
}

private class ImmersiveRevealShaders(old: ImageBitmap?, new: ImageBitmap?, width: Float, height: Float) :
    AutoCloseable {
    private val shaders = mutableListOf<Shader>()
    val oldArtwork = make(old, width, height)
    val newArtwork = make(new, width, height)

    private fun make(bitmap: ImageBitmap?, width: Float, height: Float): Shader =
        (if (bitmap == null) Shader.makeColor(0) else immersiveRevealTextureShader(bitmap, width, height)).also(shaders::add)

    override fun close() = shaders.forEach(Shader::close)
}

private data class PreparedArtwork(val input: MixArtwork, val artwork: ImmersiveArtwork?)

@Composable
private fun rememberPreparedArtwork(input: MixArtwork?, effect: RuntimeEffect,
    cache: LinkedHashMap<ImageBitmap, ImmersiveCover?>): PreparedArtwork? {
    var current by remember { mutableStateOf<PreparedArtwork?>(null) }
    LaunchedEffect(input) {
        if (input == null) return@LaunchedEffect
        val image = input.image
        val cover = if (image == null || cache.containsKey(image)) cache[image] else {
            val prepared = try {
                withContext(Dispatchers.Default) { prepareImmersiveCover(image, input.moving) { ensureActive() } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Telemetry.fault(Fault.render_init_fail, Fallback.immersive_flow)
                AmllLog.warn("沉浸式封面生成失败", failure)
                null
            }
            cache[image] = prepared
            if (cache.size > 3) cache.remove(cache.keys.first())
            prepared
        }
        current = PreparedArtwork(input, cover?.let { ImmersiveArtwork(effect, it, input.accent ?: -1) })
    }
    return current
}

@Composable
internal fun rememberImmersiveArtworkLayers(artwork: ImmersiveArtwork, reducedMotion: Boolean): List<ImmersiveArtworkLayer> {
    var visible by remember(artwork.effect) { mutableStateOf(listOf(ImmersiveArtworkLayer(artwork, 1f))) }
    LaunchedEffect(artwork, reducedMotion) {
        suspend fun fadeTo(target: ImmersiveArtwork, duration: Int) {
            val other = visible.firstOrNull { it.artwork != target }
            if (other != null) {
                val start = visible.firstOrNull { it.artwork == target }?.weight ?: 0f
                val targetBelow = visible.first().artwork == target
                animate(start, 1f, animationSpec = tween(duration)) { weight, _ ->
                    val previous = ImmersiveArtworkLayer(other.artwork, 1f - weight)
                    val incoming = ImmersiveArtworkLayer(target, weight)
                    visible = (if (targetBelow) listOf(incoming, previous) else listOf(previous, incoming))
                        .filter { it.weight > 0f }
                }
            }
            visible = listOf(ImmersiveArtworkLayer(target, 1f))
        }
        if (reducedMotion) {
            visible = listOf(ImmersiveArtworkLayer(artwork, 1f))
            return@LaunchedEffect
        }
        // A fast skip to a third cover settles the visible pair before uploading a
        // new one. Repeated skips cancel that work without stacking full-page shaders.
        if (visible.size == 2 && visible.none { it.artwork == artwork }) {
            fadeTo(visible.maxBy { it.weight }.artwork, 100)
        }
        fadeTo(artwork, 480)
    }
    return visible
}

@Composable
internal fun ImmersivePlayerBackground(layers: List<ImmersiveArtworkLayer>, anchor: Rect,
    tones: List<ImmersiveBackdropTone?>, toneMask: ImmersiveToneMask, coverage: Float = 1f,
    video: AnimatedPlayerCover? = null, layoutSettled: Boolean = true, compactWeight: Float? = null) {
    val density = LocalDensity.current.density
    val bounds = remember(anchor, density) {
        SkiaRect.makeLTRB(anchor.left * density, anchor.top * density, anchor.right * density, anchor.bottom * density)
    }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val rasterSize = viewport
    val canCache = layoutSettled && rasterSize.width > 0 && rasterSize.height > 0
    val renderers = layers.mapIndexed { index, (artwork) ->
        key(artwork) {
            val renderer = remember(artwork.effect, artwork.cover) { ImmersiveCoverRenderer(artwork.effect, artwork.cover) }
            DisposableEffect(renderer) { onDispose { renderer.close() } }
            val cache = if (canCache)
                rememberImmersiveBackdropCache(artwork, rasterSize, bounds, tones[index], toneMask,
                    settled = layers.size == 1 && coverage >= .999f) else null
            renderer to cache
        }
    }
    val metrics = visibleMetrics()
    val probe = rememberProbe(video == null || !layoutSettled)
    // Blend the opaque backgrounds in order. Track fades can reuse the same plates at each opacity.
    Canvas(Modifier.fillMaxSize().onSizeChanged { viewport = it }) {
        if (renderers.isEmpty() || coverage <= 0f) return@Canvas
        metrics?.use(Feature.IMMERSIVE)
        val opacityBudget = coverage.coerceAtMost(1f)
        val weightScale = opacityBudget / layers.sumOf { it.weight.toDouble() }.toFloat()
        var covered = 1f - opacityBudget
        drawIntoCanvas { canvas ->
            for (index in renderers.indices) {
                val (renderer, cache) = renderers[index]
                val cover = layers[index].artwork.cover
                val weight = layers[index].weight * weightScale
                covered += weight
                val opacity = (weight / covered).coerceIn(0f, 1f)
                val frame = video?.takeIf { cover.moving && it.poster === cover.original }?.frame?.takeIf {
                    it !== cover.original
                }
                if (frame != null && index == 0) {
                    metrics?.use(Feature.VIDEO)
                    // Decoded video is source-paced. Do not assume a display-rate budget.
                    if (metrics != null) probe?.draw(Mode.imm,System.nanoTime(),metrics.playing,0)
                }
                val plate = if (rasterSize.width.toFloat() == size.width && rasterSize.height.toFloat() == size.height) {
                    cache?.plateFor(canvas.skiaCanvas) { context ->
                        ImmersiveBackdropPlate.renderOnGpu(context, renderer, cover, rasterSize.width, rasterSize.height,
                            bounds, tones[index], toneMask)
                    }
                } else null
                if (plate == null) {
                    renderer.draw(canvas.skiaCanvas, size.width, size.height, bounds, tones[index], opacity = opacity,
                        regionBlend = toneMask, video = frame, compactWeight = compactWeight)
                } else {
                    plate.draw(canvas.skiaCanvas, opacity, moving = frame != null) { patch ->
                        renderer.draw(canvas.skiaCanvas, size.width, size.height, bounds, tones[index], opacity = opacity,
                            regionBlend = toneMask, video = frame, drawBounds = patch)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ImmersiveCoverButton(modifier: Modifier, toggleLabel: String, onToggleLyrics: () -> Unit) {
    Box(modifier.clickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = toggleLabel,
        onClick = onToggleLyrics)
        .semantics { contentDescription = "歌曲封面" })
}
