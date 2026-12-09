package io.github.gaboron.amllspw.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import io.github.gaboron.amllspw.cover.ImmersiveInk
import io.github.gaboron.amllspw.cover.blurredCoverArtwork
import io.github.gaboron.amllspw.cover.immersiveInkFamilies
import io.github.gaboron.amllspw.cover.immersivePagePalette
import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ENHANCED_PLAYING_SPEED = 1.45
private const val ENHANCED_PAUSED_SPEED = 0.36
private const val PLAYBACK_SAMPLE_INTERVAL_NANOS = 100_000_000L
internal const val FLOW_LUMINANCE_LIMIT = 0.13
// Include room for sRGB quantization and the shader's inexpensive luminance approximation.
private val flowBackdropBounds = listOf(intArrayOf(0xff000000.toInt(), 0xff686868.toInt()))

private data class FlowCover(val standard: ImageBitmap?, val enhanced: ImageBitmap?, val palette: List<Int>)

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
    val requestedCover = FlowCover(presentation.backgroundArtwork, presentation.enhancedBackgroundArtwork, presentation.palette)
    var cover by remember {
        mutableStateOf(if (videoPoster == null && !coverPending) requestedCover else FlowCover(null, null, emptyList()))
    }
    LaunchedEffect(requestedCover, presentation.artworkLoading, videoPoster, coverPending) {
        if (coverPending) return@LaunchedEffect
        if (videoPoster != null) {
            // Keep the outgoing field until the new poster's textures are ready.
            cover = withContext(Dispatchers.Default) {
                val standard = runCatching { blurredCoverArtwork(videoPoster) }.getOrNull()
                val enhanced = runCatching { blurredCoverArtwork(videoPoster, enhanced = true) }.getOrNull()
                FlowCover(standard, enhanced, emptyList())
            }
        } else if (!presentation.artworkLoading) {
            cover = requestedCover
        }
    }
    val artwork = if (enhancedFlow) cover.enhanced ?: cover.standard else cover.standard
    val effect = ArtworkFlowRenderer.shader.rememberValue()
    val flow = remember(effect) { effect?.let { runCatching { ArtworkFlowRenderer(it) }.getOrNull() } }
    val fallbackColors = if (flow == null) List(4) { index ->
        animateColorAsState(Color(cover.palette.getOrElse(index) { 0xff233149.toInt() }),
            tween(if (reducedMotion) 0 else 1600)).value
    } else emptyList()
    val enhancementTarget = if (enhancedFlow && artwork != null) 1f else 0f
    val enhancement = if (reducedMotion) rememberUpdatedState(enhancementTarget)
        else animateFloatAsState(enhancementTarget, tween(1200))
    var seconds by remember { mutableFloatStateOf(0f) }
    var flowSeconds by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(reducedMotion, enhancedFlow) {
        if (reducedMotion) return@LaunchedEffect
        var start = Long.MIN_VALUE
        var previousFrame = Long.MIN_VALUE
        var nextPlaybackSample = Long.MIN_VALUE
        val initial = seconds
        var speed = 1.0
        var targetSpeed = speed
        while (true) withFrameNanos { now ->
            if (enhancedFlow && now >= nextPlaybackSample) {
                targetSpeed = if (readPlayback().playing == false) ENHANCED_PAUSED_SPEED else ENHANCED_PLAYING_SPEED
                nextPlaybackSample = now + PLAYBACK_SAMPLE_INTERVAL_NANOS
            }
            if (start == Long.MIN_VALUE) {
                start = now
                previousFrame = now
                speed = targetSpeed
            }
            val elapsed = (now - previousFrame) / 1_000_000_000.0
            previousFrame = now
            // Ease transport changes while integrating the phase, so colors keep their positions.
            speed += (targetSpeed - speed) * (elapsed / .25).coerceAtMost(1.0)
            activePointer?.advance(elapsed.toFloat())
            flowSeconds += elapsed * speed
            seconds = initial + (now - start) / 1_000_000_000f
        }
    }
    DisposableEffect(flow) { onDispose { flow?.close() } }
    Canvas(Modifier.fillMaxSize()) {
        val expansion = (bassSpectrum?.bassExpansion() ?: 0f) * .085f
        if (flow == null) {
            drawFluidBackground(fallbackColors.map { it.toArgb() }, flowSeconds.toFloat(), expansion)
            drawRect(Color.Black.copy(alpha = .60f))
        } else drawIntoCanvas {
            flow.draw(it.skiaCanvas, size.width, size.height, seconds, flowSeconds.toFloat(),
                artwork, cover.palette, enhancement.value, reducedMotion, pointer, expansion)
        }
    }
}
