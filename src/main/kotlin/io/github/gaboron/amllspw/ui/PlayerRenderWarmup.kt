package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import io.github.gaboron.amllspw.timeline.PlaybackClock
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import kotlinx.coroutines.runBlocking

internal val playerWindowWarmup = PlayerRenderResource(::warmPlayerWindow)
internal val playerGlassWarmup = PlayerRenderResource(::warmPlayerGlass)

@OptIn(ExperimentalComposeUiApi::class)
internal fun withWarmupScene(
    width: Int, height: Int, density: Density = Density(1f),
    content: @Composable () -> Unit,
    render: (ImageComposeScene) -> Unit,
) = runBlocking {
    // The scene's default Unconfined dispatcher can run a layer update on the host's
    // snapshot notifier (AWT). Use the current warmup thread's event loop instead.
    val scene = ImageComposeScene(width, height, density, coroutineContext = coroutineContext, content = content)
    try {
        render(scene)
    } finally {
        scene.close()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun warmPlayerWindow() {
    val expanded = mutableStateOf(false)
    // Exercise real layout and drawing at desktop proportions without host calls or live polling.
    val track = LyricsPresentation(trackKey = "preview", title = "Title", artist = "Artist", durationMs = 180_000L)
    val options = RenderOptions()
    val playback = PlaybackClock.Sample(0, false, 0, 1f)
    withWarmupScene(320, 180, Density(.33f), content = {
        CompositionLocalProvider(LocalPlayerVisible provides false) {
            WindowPlayerAnimation(expanded.value, reducedMotion = false) {
                PlayerPage(track, options, Modifier, onPlayback = { playback }, onSeek = {}, onTransport = {}) {
                    NativeLyricsSurface(track, options, Modifier.fillMaxSize(), onTime = { 0L },
                        onSeek = {}, showSecondary = true)
                }
            }
        }
    }) { scene ->
        scene.render(0L).close()
        expanded.value = true
        for (time in listOf(16L, 32L, 352L)) scene.render(time * 1_000_000).close()
        expanded.value = false
        for (time in listOf(368L, 384L, 624L)) scene.render(time * 1_000_000).close()
    }
}

/** Exercise the glass blur, rim, shadow and morph without opening a popup or capturing the live page. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun warmPlayerGlass() {
    val anchor = Rect(4f, 4f, 34f, 34f)
    val card = Rect(30f, 24f, 126f, 110f)
    val source = PlayerGlassMotion.source(anchor)
    val settled = PlayerGlassMotion.open(source, card, 1f, 1f, anchor)
    val steps = listOf(
        PlayerGlassMotion.open(source, card, .23f, 1f, anchor),
        settled,
        PlayerGlassMotion.close(settled, anchor, .34f, returnToAnchor = true),
    )
    val step = mutableStateOf(steps.first())
    val dark = mutableStateOf(true)
    withWarmupScene(128, 112, content = {
        val backdrop = rememberCanvasBackdrop { drawRect(Brush.linearGradient(listOf(Color.Black, Color.White))) }
        val frame = step.value
        val outline = frame.outline
        Box(Modifier.size(outline.bounds.width.dp, outline.bounds.height.dp).playerGlassSurface(backdrop, dark.value,
            shape = { frame.surfaceShape(Density(1f)) }, optics = { frame.optics }, frost = { frame.frost }, opacity = { frame.opacity },
            clipResult = { frame === steps.last() }))
    }) { scene ->
        for ((index, frame) in steps.withIndex()) {
            step.value = frame
            dark.value = index != 1
            scene.render(index * 16_666_667L).close()
        }
    }
}
