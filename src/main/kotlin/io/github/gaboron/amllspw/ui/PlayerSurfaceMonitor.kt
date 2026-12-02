package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.math.roundToInt

/** Observe the canvas inherited from the host before entering the player's own layer. */
internal data class PlayerSurfacePaint(val size: Size, val clip: Rect, val attempt: Int = 0) {
    fun covers(window: IntSize): Boolean {
        val visible = clip.intersect(Rect(0f, 0f, size.width, size.height))
        // The bottom sheet may start below the title bar and leave a small window inset.
        return visible.width >= window.width * .85f && visible.height >= window.height * .85f
    }

    fun describe() = "size=${size.width.roundToInt()}x${size.height.roundToInt()} " +
        "recordingClip=${clip.left.roundToInt()},${clip.top.roundToInt()},${clip.right.roundToInt()},${clip.bottom.roundToInt()} " +
        "attempt=$attempt"
}

private class PlayerSurfaceProbe {
    val redraw = mutableIntStateOf(0)
    var finished = false
    var latest: PlayerSurfacePaint? = null
        private set
    var full: PlayerSurfacePaint? = null
        private set

    fun observe(paint: PlayerSurfacePaint, window: IntSize) {
        latest = paint
        if (paint.covers(window)) full = paint
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.monitorPlayerSurface(presentation: LyricsPresentation, mixPhase: MixPhase?,
    expanded: Boolean, sheetAlpha: Float, bypassHostGlass: Boolean, hostGlass: String, background: String): Modifier {
    val window = LocalAwtWindow.current as? ComposeWindow ?: return this
    val info = LocalWindowInfo.current
    val windowSize = info.containerSize
    if (!expanded || !info.isWindowFocused || windowSize.width <= 0 || windowSize.height <= 0) return this
    val loading = presentation.artworkLoading
    val probe = remember(windowSize, presentation.trackKey, loading, mixPhase, bypassHostGlass, hostGlass, background) {
        PlayerSurfaceProbe()
    }
    val alpha by rememberUpdatedState(sheetAlpha)
    LaunchedEffect(probe) {
        delay(240)
        val retry = probe.full == null
        if (retry) {
            // Schedule one fresh root draw outside the host's current render pass.
            probe.redraw.intValue++
            window.repaint()
            delay(240)
        }
        probe.finished = true
        val paint = probe.full ?: probe.latest
        val backend = window.renderApi.name
        val line = "${Instant.now()} backend=$backend window=${windowSize.width}x${windowSize.height} " +
            "mode=${if (bypassHostGlass) "B" else "A"} hostGlass=$hostGlass background=$background " +
            "loading=$loading mix=${mixPhase ?: "none"} alpha=$alpha retry=$retry recordingCoversViewport=${probe.full != null} " +
            (paint?.describe() ?: "no-draw")
        withContext(Dispatchers.IO) { PlayerSurfaceTrace.record(line) }
    }
    return drawWithContent {
        val paint = if (!probe.finished && probe.full == null) {
            val bounds = drawContext.canvas.skiaCanvas.localClipBounds
            PlayerSurfacePaint(size, Rect(bounds.left, bounds.top, bounds.right, bounds.bottom), probe.redraw.intValue)
        } else null
        drawContent()
        if (paint != null) probe.observe(paint, windowSize)
    }
}

/** Keep a small local sample of the last cover handoffs, with no track names or paths. */
private object PlayerSurfaceTrace {
    private val history = ArrayDeque<String>()

    @Synchronized
    fun record(line: String) {
        val appData = System.getenv("LOCALAPPDATA")?.takeIf(String::isNotBlank) ?: return
        if (history.size >= 24) history.removeFirst()
        history.addLast(line)
        runCatching {
            val folder = Files.createDirectories(Path.of(appData, "amll-into-spw"))
            Files.writeString(folder.resolve("player-render.log"), history.joinToString("\n", postfix = "\n"))
        }
    }
}
