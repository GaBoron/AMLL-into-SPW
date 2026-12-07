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

private data class FlowCover(val standard: ImageBitmap?, val enhanced: ImageBitmap?, val palette: List<Int>)

/** Keep the outgoing cover while artwork loads and preserve the flow phase through speed changes. */
@Composable
internal fun PlayerBackground(presentation: LyricsPresentation, reducedMotion: Boolean, enhancedFlow: Boolean) {
    val requestedCover = FlowCover(presentation.backgroundArtwork, presentation.enhancedBackgroundArtwork, presentation.palette)
    var cover by remember { mutableStateOf(requestedCover) }
    LaunchedEffect(requestedCover, presentation.artworkLoading) {
        if (!presentation.artworkLoading) cover = requestedCover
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
    var flowSeconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(reducedMotion, enhancedFlow) {
        if (!reducedMotion) {
            var start = 0L
            val initial = seconds
            val initialFlow = flowSeconds
            val speed = if (enhancedFlow) 2.2f else 1f
            while (true) withFrameNanos { now ->
                if (start == 0L) start = now
                val elapsed = (now - start) / 1_000_000_000f
                seconds = initial + elapsed
                flowSeconds = initialFlow + elapsed * speed
            }
        }
    }
    DisposableEffect(flow) { onDispose { flow?.close() } }
    Canvas(Modifier.fillMaxSize()) {
        if (flow == null) drawFluidBackground(fallbackColors.map { it.toArgb() }, flowSeconds)
        else drawIntoCanvas {
            flow.draw(it.skiaCanvas, size.width, size.height, seconds, flowSeconds,
                artwork, cover.palette, enhancement.value, reducedMotion)
        }
    }
}
