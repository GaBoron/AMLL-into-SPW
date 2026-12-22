package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.telemetry.*

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import io.github.gaboron.amllspw.cover.ImmersiveInk
import io.github.gaboron.amllspw.cover.FlowArtwork
import io.github.gaboron.amllspw.cover.immersiveInkFamilies
import io.github.gaboron.amllspw.cover.immersivePagePalette
import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val FLOW_LUMINANCE_LIMIT = 0.13
// Include room for sRGB quantization and the shader's inexpensive luminance approximation.
private val flowBackdropBounds = listOf(intArrayOf(0xff000000.toInt(), 0xff686868.toInt()))

private data class FlowCover(val texture: ImageBitmap?, val palette: List<Int>)

@Composable
internal fun rememberFlowInk(presentation: LyricsPresentation, colored: Boolean, videoAccent: Int? = null): ImmersiveInk {
    val accent = videoAccent ?: presentation.lyricGlowColor
    val colors = presentation.palette
    return remember(colored, accent, colors) {
        val families = if (colored) immersiveInkFamilies(accent, colors.toIntArray()) else emptyList()
        // Both fluid backgrounds enforce this range even between covers or while the texture rotates.
        immersivePagePalette(flowBackdropBounds, families, adjustBackdrop = false).ink
    }
}

/** Keep the outgoing cover while artwork loads and preserve the flow phase through speed changes. */
@Composable
internal fun PlayerBackground(
    presentation: LyricsPresentation, reducedMotion: Boolean, enhancedFlow: Boolean,
    pointer: ArtworkFlowFluid? = null,
    bassSpectrum: PlayerSpectrumMotion? = null,
    videoPoster: ImageBitmap? = null,
    coverPending: Boolean = false,
    onPlayback: () -> PlaybackClock.Sample,
) {
    val readPlayback by rememberUpdatedState(onPlayback)
    val activePointer by rememberUpdatedState(pointer)
    val source = if (videoPoster != null) remember(videoPoster) { FlowArtwork(videoPoster) } else presentation.flowArtwork
    val palette = if (videoPoster == null) presentation.palette else emptyList()
    var cover by remember { mutableStateOf(FlowCover(source?.cached(enhancedFlow), palette)) }
    VisiblePlayerEffect(source, palette, enhancedFlow, presentation.artworkLoading, coverPending) {
        if (coverPending || (videoPoster == null && presentation.artworkLoading)) return@VisiblePlayerEffect
        // Retain the outgoing texture until the next one is ready, including during a mode switch.
        val texture = source?.cached(enhancedFlow) ?: source?.let {
            withContext(Dispatchers.Default) { runCatching { it.prepare(enhancedFlow) }.getOrNull() }
        }
        cover = FlowCover(texture, palette)
    }
    val artwork = if (coverPending || (videoPoster == null && presentation.artworkLoading)) cover.texture
        else source?.cached(enhancedFlow) ?: cover.texture
    val metrics = visibleMetrics()
    val probe = rememberProbe(reducedMotion)
    val effect = ArtworkFlowRenderer.shader.rememberValue()
    val flow = remember(effect) {
        if (effect == null) null else runCatching { ArtworkFlowRenderer(effect) }
            .onFailure { Telemetry.fault(Fault.render_init_fail, Fallback.flow_canvas) }.getOrNull()
    }
    val fallbackColors = if (flow == null) List(4) { index ->
        animateColorAsState(Color(cover.palette.getOrElse(index) { 0xff233149.toInt() }),
            tween(if (reducedMotion) 0 else 1600)).value
    } else emptyList()
    val enhancementTarget = if (enhancedFlow && artwork != null) 1f else 0f
    val enhancement = if (reducedMotion) rememberUpdatedState(enhancementTarget)
        else animateFloatAsState(enhancementTarget, tween(1200))
    var seconds by remember { mutableFloatStateOf(0f) }
    var flowSeconds by remember { mutableDoubleStateOf(0.0) }
    VisiblePlayerEffect(reducedMotion, enhancedFlow) {
        if (reducedMotion) return@VisiblePlayerEffect
        var start = Long.MIN_VALUE
        val initial = seconds
        val motion = ArtworkMotionClock()
        val cadence = FlowCadence()
        var phase = flowSeconds
        while (true) withFrameNanos { now ->
            if (start == Long.MIN_VALUE) start = now
            val pointerActive = activePointer?.visible == true
            val due = cadence.due(now)
            if (!due && activePointer == null) return@withFrameNanos
            val delta = motion.advance(now, if (enhancedFlow) readPlayback else null)
            activePointer?.advance(motion.elapsed.toFloat())
            phase += if (enhancedFlow) delta * ArtworkMotionClock.FLOW_PLAYING else delta
            if (!due && !pointerActive && activePointer?.visible != true)
                return@withFrameNanos
            flowSeconds = phase
            seconds = initial + (now - start) / 1_000_000_000f
        }
    }
    DisposableEffect(flow) { onDispose { flow?.close() } }
    val badApple = LocalBadApple.current
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val expansion = (bassSpectrum?.bassExpansion() ?: 0f) * .085f
        if (flow == null) {
            if (effect != null || ArtworkFlowRenderer.shader.failed) {
                metrics?.use(Feature.FLOW)
                probe?.background(Mode.fallback, 60)
            }
            drawFluidBackground(fallbackColors.map { it.toArgb() }, flowSeconds.toFloat(), expansion)
            if (!badApple) drawRect(Color.Black.copy(alpha = .60f))
        } else drawIntoCanvas {
            val enhanced = enhancedFlow && artwork != null && enhancement.value > 0f
            metrics?.use(if (enhanced) Feature.ENHANCED else Feature.FLOW)
            probe?.background(if (enhanced) Mode.enh else Mode.flow, 60)
            flow.draw(it.skiaCanvas, size.width, size.height, seconds, flowSeconds.toFloat(),
                artwork, cover.palette, enhancement.value, reducedMotion, pointer, expansion, badApple)
        }
    }
}
