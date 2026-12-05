package io.github.gaboron.amllspw.ui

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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.cover.ImmersiveCover
import io.github.gaboron.amllspw.cover.ImmersiveBackdropSamples
import io.github.gaboron.amllspw.cover.ImmersiveBackdropTone
import io.github.gaboron.amllspw.cover.ImmersiveCoverRenderer
import io.github.gaboron.amllspw.cover.ImmersiveInk
import io.github.gaboron.amllspw.cover.ImmersiveRevealMask
import io.github.gaboron.amllspw.cover.ImmersiveRevealInkTone
import io.github.gaboron.amllspw.cover.ImmersiveRevealProgress
import io.github.gaboron.amllspw.cover.ImmersiveRevealRenderer
import io.github.gaboron.amllspw.cover.ImmersiveRevealTextures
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
    val revealInkTone: ImmersiveRevealInkTone? = null)
internal data class ImmersiveArtworkReveal(val outgoing: ImmersiveArtwork?, val incoming: ImmersiveArtwork?,
    val progress: ImmersiveRevealProgress, val textures: ImmersiveRevealReadiness) {
    val needsBackground: Boolean get() = outgoing == null || incoming == null
}

internal class ImmersiveRevealReadiness {
    var ready by mutableStateOf(false)
        private set

    fun prepared() { ready = true }
}

internal data class PlayerImmersiveArtwork(val layers: List<ImmersiveArtworkLayer> = emptyList(),
    val reveal: ImmersiveArtworkReveal? = null)

private fun settledArtwork(artwork: ImmersiveArtwork?) =
    PlayerImmersiveArtwork(listOfNotNull(artwork?.let { ImmersiveArtworkLayer(it, 1f) }))

private data class ImmersiveArtworkColors(
    val rasters: List<ImmersiveBackdropSamples?>, val regions: List<IntArray>?, val surroundings: IntArray,
    val tone: ImmersiveBackdropTone?, val materials: List<ImmersiveBackdropSamples?>,
)

private data class ImmersivePaletteLayout(val anchor: Rect, val regions: List<Rect>)

internal val LocalImmersiveControlInk = staticCompositionLocalOf<ImmersiveInk?> { null }

@Composable
internal fun ImmersiveControlInk(ink: ImmersiveInk?, content: @Composable () -> Unit) {
    val primary = ink?.let { Color(it.primary) } ?: LocalPlayerColor.current
    CompositionLocalProvider(LocalPlayerColor provides primary, LocalImmersiveControlInk provides ink, content = content)
}

@Composable
internal fun rememberImmersivePlayerPalette(layers: List<ImmersiveArtworkLayer>, style: AmllPlayerStyle,
    lyricTop: Float, colored: Boolean, hasCornerControls: Boolean = false,
    reveal: ImmersiveArtworkReveal? = null): ImmersivePlayerPalette {
    val density = LocalDensity.current.density
    val showingReveal = reveal != null
    // A cover owns its page ink and tone across the lyric toggle. Sample each layout
    // against its own cover position so the artwork is only counted beneath real content.
    val layouts = remember(style, lyricTop, density, hasCornerControls) {
        fun bounds(left: Float, top: Float, right: Float, bottom: Float) =
            Rect(left * density, top * density, right * density, bottom * density)
        val lyrics = bounds(style.lyricContentLeft, lyricTop, style.lyricContentRight,
            style.height - if (style.vertical) 0f else 48f)
        val cornerRight = style.width - style.em * 2
        listOf(false, true).map { hidden ->
            val cover = style.cover(hidden)
            val controlsTop = if (style.vertical) cover.bottom + style.em else style.controlsTop
            val regions = buildList {
                if (!hidden) add(lyrics)
                add(when {
                    !style.vertical -> bounds(cover.left, controlsTop, cover.right, controlsTop + style.controlsHeight)
                    hidden -> bounds(style.edge, controlsTop, style.width - style.edge, style.height - 24f)
                    else -> bounds(style.edge + style.smallCover + style.em, style.smallHeaderTop,
                        style.width - style.edge, style.smallHeaderTop + style.smallCover)
                })
                if (hasCornerControls) add(bounds(cornerRight - 40, style.height - 56, cornerRight, style.height - 16))
            }
            ImmersivePaletteLayout(bounds(cover.left, cover.top, cover.right, cover.bottom), regions)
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
            remember(artwork, layouts, style.width, style.height, density, colored, showingReveal) {
                fun sample(tone: ImmersiveBackdropTone? = null, materialOnly: Boolean = false) =
                    layouts.map { layout ->
                        if (style.width > 0f && style.height > 0f) runCatching {
                            ImmersiveBackdropSamples.render(artwork.effect, artwork.cover, style.width * density,
                                style.height * density, layout.anchor, tone, materialOnly)
                        }.getOrNull() else null
                    }
                val sampled = sample()
                val surroundings = artwork.cover.surroundings.toIntArray()
                val families = if (colored) immersiveInkFamilies(artwork.accent, surroundings) else emptyList()
                // Hold each artwork's tone mapping steady while the reveal boundary moves.
                val tone = immersivePagePalette(regionColors(sampled) ?: listOf(surroundings), families).backdropTone
                val displayed = if (tone == null) sampled else sample(tone)
                val corrected = if (tone == null) surroundings else IntArray(surroundings.size) { tone.color(surroundings[it]) }
                val material = if (showingReveal) sample(tone, materialOnly = true) else emptyList()
                ImmersiveArtworkColors(displayed, regionColors(displayed), corrected, tone, material)
            }
        }
    }
    // Re-evaluate contrast at sampled progress steps while the GPU animates independent frames.
    val contrastProgress = reveal?.progress?.let {
        ImmersiveRevealProgress((it.ground * 20f).roundToInt() / 20f, (it.detail * 20f).roundToInt() / 20f)
    }
    val tintReady = reveal?.textures?.ready == true
    return remember(layers, samples, colored, contrastProgress, tintReady) {
        val masks = layouts.map { layout -> contrastProgress?.let {
            ImmersiveRevealMask(style.width * density, style.height * density, layout.anchor, it)
        } }
        val regions = layouts.flatMap { it.regions }
        val spatial = contrastProgress != null && samples.size == 2 &&
            samples.all { it.rasters.none { raster -> raster == null } && it.materials.none { raster -> raster == null } }
        val weights = if (spatial) {
            val exposed = layouts.flatMapIndexed { index, layout ->
                val mask = checkNotNull(masks[index])
                layout.regions.map { mask.ground(it.center.x, it.center.y) }
            }.average().toFloat()
            listOf(1f - exposed, exposed)
        } else layers.map { it.weight }
        val surroundings = layers.map { it.artwork.cover.surroundings.toIntArray() }
        val blended = if (spatial) {
            layouts.flatMapIndexed { index, layout ->
                val outgoing = checkNotNull(samples[0].rasters[index])
                val incoming = checkNotNull(samples[1].rasters[index])
                val oldMaterial = checkNotNull(samples[0].materials[index])
                val newMaterial = checkNotNull(samples[1].materials[index])
                val mask = checkNotNull(masks[index])
                layout.regions.map { outgoing.revealColors(it, incoming, oldMaterial, newMaterial, mask) }
            }
        } else if (samples.all { it.regions != null }) {
            List(regions.size) { region -> blendImmersiveColors(samples.map { checkNotNull(it.regions)[region] }, weights) }
        } else listOf(blendImmersiveColors(samples.map { it.surroundings }, weights))
        val accent = blendImmersiveColors(layers.map { intArrayOf(it.artwork.accent) }, weights).single()
        val families = if (colored) immersiveInkFamilies(accent, blendImmersiveColors(surroundings, weights)) else emptyList()
        val preserveAccent = spatial && tintReady && colored
        val page = immersivePagePalette(blended, families, adjustBackdrop = preserveAccent, preserveAccent = preserveAccent)
        ImmersivePlayerPalette(page.ink, samples.map { it.tone },
            page.backdropTone?.let { ImmersiveRevealInkTone(it, regions) })
    }
}

internal val immersivePlayerShader = PlayerRenderResource(ImmersiveCoverRenderer::makeEffect)

@Composable
internal fun rememberPlayerImmersiveArtwork(presentation: LyricsPresentation, mix: PlayerMix?,
    reducedMotion: Boolean): PlayerImmersiveArtwork {
    val effect = immersivePlayerShader.rememberValue() ?: return PlayerImmersiveArtwork()
    val cache = remember { LinkedHashMap<ImageBitmap, ImmersiveCover?>(4, .75f, true) }
    val source = if (presentation.artworkLoading) null else MixArtwork(presentation.artwork, presentation.lyricGlowColor)
    val current = rememberPreparedArtwork(source, effect, cache)?.artwork
    if (mix == null) return PlayerImmersiveArtwork(
        if (current != null) rememberImmersiveArtworkLayers(current, reducedMotion) else emptyList(),
    )
    return key(mix.sequence) {
        val held = remember { current }
        val outgoing = rememberPreparedArtwork(mix.outgoingArtwork, effect, cache)
        val incoming = rememberPreparedArtwork(mix.incomingArtwork, effect, cache)
        val old = held ?: outgoing?.artwork
        // A clock handoff may arrive before cover IO. Keep the visible plate until
        // both sides have settled, including a confirmed absence of cover art.
        if (incoming == null || incoming.input != mix.incomingArtwork ||
            held == null && outgoing?.input != mix.outgoingArtwork) {
            settledArtwork(old)
        } else {
            val new = incoming.artwork
            val textures = remember(old, new) { ImmersiveRevealReadiness() }
            val progress = rememberImmersiveMixProgress(mix, textures.ready)
            when {
                mix.phase == MixPhase.Finished && !textures.ready -> settledArtwork(new)
                progress.ground >= 1f && progress.detail >= 1f -> settledArtwork(new)
                old == null && new == null -> PlayerImmersiveArtwork()
                old != null && new != null && old.cover === new.cover ->
                    settledArtwork(if (presentation.trackKey == mix.outgoingKey) old else new)
                else -> PlayerImmersiveArtwork(
                    listOfNotNull(old, new).map { ImmersiveArtworkLayer(it, 1f) },
                    ImmersiveArtworkReveal(old, new, progress, textures),
                )
            }
        }
    }
}

@Composable
internal fun ImmersivePlayerReveal(reveal: ImmersiveArtworkReveal, anchor: Rect, settledAnchor: Rect,
    style: AmllPlayerStyle, layoutSettled: Boolean, tones: List<ImmersiveBackdropTone?>, ink: ImmersiveRevealInkTone?) {
    val density = LocalDensity.current.density
    val width = style.width * density
    val height = style.height * density
    val bounds = remember(settledAnchor, density) {
        SkiaRect.makeLTRB(settledAnchor.left * density, settledAnchor.top * density,
            settledAnchor.right * density, settledAnchor.bottom * density)
    }
    val old = reveal.outgoing
    val new = reveal.incoming
    val oldTone = old?.let { tones.firstOrNull() }
    val newTone = new?.let { tones.lastOrNull() }
    val transition = remember { runCatching { ImmersiveRevealRenderer() }.getOrNull() }
    DisposableEffect(transition) { onDispose { transition?.close() } }
    var textures by remember(old, new, width, height, bounds, oldTone, newTone) {
        mutableStateOf<Pair<ImmersiveRevealTextures?, ImmersiveRevealTextures?>?>(null)
    }
    LaunchedEffect(old, new, width, height, bounds, oldTone, newTone) {
        if (transition == null || width <= 0f || height <= 0f) return@LaunchedEffect
        delay(48) // Coalesce viewport changes before allocating the plates.
        textures = try {
            withContext(Dispatchers.Default) {
                rasterizeImmersiveReveal(old?.cover, new?.cover, width, height, bounds, oldTone, newTone) { ensureActive() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            System.err.println("AMLL: 沉浸封面过渡预渲染失败：${failure.message}")
            null
        }
    }
    val ready = textures
    val shaders = if (transition != null && ready != null && layoutSettled) remember(ready, width, height) {
        runCatching { ImmersiveRevealShaders(ready.first, ready.second, width, height) }.onFailure {
            System.err.println("AMLL: 沉浸封面过渡贴图不可用：${it.message}")
        }.getOrNull()
    } else null
    DisposableEffect(shaders) { onDispose { shaders?.close() } }
    if (transition == null || shaders == null) {
        // During a layout move the prerendered plates may be unavailable. Keep the
        // live cover anchored and advance with the mix clock until the plates are ready.
        val incoming = ((reveal.progress.ground + reveal.progress.detail) * .5f).coerceIn(0f, 1f)
        val visible = listOfNotNull(
            old?.takeIf { incoming < 1f }?.let { ImmersiveArtworkLayer(it, 1f - incoming) to oldTone },
            new?.takeIf { incoming > 0f }?.let { ImmersiveArtworkLayer(it, incoming) to newTone },
        )
        if (visible.isNotEmpty()) ImmersivePlayerBackground(visible.map { it.first }, anchor,
            visible.map { it.second }, coverage = visible.sumOf { it.first.weight.toDouble() }.toFloat())
        return
    }
    SideEffect { reveal.textures.prepared() }
    Canvas(Modifier.fillMaxSize()) {
        drawIntoCanvas {
            transition.draw(it.skiaCanvas, size.width, size.height, bounds, reveal.progress,
                shaders.oldArtwork, shaders.oldMaterial, shaders.newArtwork, shaders.newMaterial, ink)
        }
    }
}

private class ImmersiveRevealShaders(old: ImmersiveRevealTextures?, new: ImmersiveRevealTextures?, width: Float, height: Float) :
    AutoCloseable {
    private val shaders = mutableListOf<Shader>()
    val oldArtwork = make(old?.artwork, width, height)
    val oldMaterial = make(old?.material, width, height)
    val newArtwork = make(new?.artwork, width, height)
    val newMaterial = make(new?.material, width, height)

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
                withContext(Dispatchers.Default) { prepareImmersiveCover(image) { ensureActive() } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                System.err.println("AMLL: 沉浸式封面生成失败：${failure.message}")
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
    tones: List<ImmersiveBackdropTone?>, coverage: Float = 1f) {
    val renderers = layers.map { (artwork) ->
        key(artwork) {
            val renderer = remember(artwork.effect, artwork.cover) { ImmersiveCoverRenderer(artwork.effect, artwork.cover) }
            DisposableEffect(renderer) { onDispose { renderer.close() } }
            renderer
        }
    }
    // Each shader paints an opaque plate. Blend by paint alpha on the same canvas so that
    // interrupted fades do not build and reorder full-window offscreen surfaces.
    Canvas(Modifier.fillMaxSize()) {
        if (renderers.isEmpty() || coverage <= 0f) return@Canvas
        val bounds = SkiaRect.makeLTRB(anchor.left.dp.toPx(), anchor.top.dp.toPx(),
            anchor.right.dp.toPx(), anchor.bottom.dp.toPx())
        val opacityBudget = coverage.coerceAtMost(1f)
        val weightScale = opacityBudget / layers.sumOf { it.weight.toDouble() }.toFloat()
        var covered = 1f - opacityBudget
        drawIntoCanvas { canvas ->
            for (index in renderers.indices) {
                val weight = layers[index].weight * weightScale
                covered += weight
                val opacity = (weight / covered).coerceIn(0f, 1f)
                renderers[index].draw(canvas.skiaCanvas, size.width, size.height, bounds, tones[index], opacity = opacity)
            }
        }
    }
}

@Composable
internal fun ImmersiveCoverButton(modifier: Modifier, toggleLabel: String, onToggleLyrics: () -> Unit) {
    Box(modifier.clickable(role = Role.Button, onClickLabel = toggleLabel, onClick = onToggleLyrics)
        .semantics { contentDescription = "歌曲封面" })
}
