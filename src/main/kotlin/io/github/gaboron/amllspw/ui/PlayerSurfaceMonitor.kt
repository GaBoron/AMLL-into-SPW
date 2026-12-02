package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.tooling.ComposeToolingApi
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.EventQueue
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import javax.imageio.ImageIO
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
    expanded: Boolean, sheetAlpha: Float, bypassHostGlass: Boolean, hostGlass: String, background: String,
    directSurface: Boolean, windowContent: Boolean, viewportClipApplied: () -> Boolean?): Modifier {
    val window = LocalAwtWindow.current as? ComposeWindow ?: return this
    val info = LocalWindowInfo.current
    val windowSize = info.containerSize
    if (!expanded || !info.isWindowFocused || windowSize.width <= 0 || windowSize.height <= 0) return this
    if (bypassHostGlass || background != PlayerBackgroundMode.NORMAL.setting || directSurface) CapturePlayerComposition(window)
    val loading = presentation.artworkLoading
    val probe = remember(windowSize, presentation.trackKey, loading, mixPhase, bypassHostGlass, hostGlass, background, directSurface, windowContent) {
        PlayerSurfaceProbe()
    }
    val alpha by rememberUpdatedState(sheetAlpha)
    val readViewportClip by rememberUpdatedState(viewportClipApplied)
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
        val sheetClip = when (readViewportClip()) {
            true -> "viewport"
            false -> "native"
            null -> "unobserved"
        }
        val line = "${Instant.now()} backend=$backend window=${windowSize.width}x${windowSize.height} " +
            "mode=${if (bypassHostGlass) "B" else "A"} hostGlass=$hostGlass background=$background " +
            "mount=${if (windowContent) "window-content" else "host-sheet"} " +
            "surface=${if (directSurface && alpha == 1f) "direct" else "layered"} sheetClip=$sheetClip " +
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

@OptIn(ComposeToolingApi::class)
@Composable
private fun CapturePlayerComposition(window: ComposeWindow) {
    val scope = rememberCoroutineScope()
    DisposableEffect(window) {
        val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        val dispatcher = KeyEventDispatcher { event ->
            if (!window.isFocused || event.keyCode != KeyEvent.VK_F8 ||
                !event.isControlDown || !event.isShiftDown || event.isAltDown || event.isMetaDown) {
                return@KeyEventDispatcher false
            }
            if (event.id == KeyEvent.KEY_RELEASED) EventQueue.invokeLater {
                if (!scope.isActive || !window.isFocused) return@invokeLater
                // Compose redraws the scene into a CPU image independently of window presentation.
                val frame = runCatching { window.captureContentToImage() }.getOrNull()
                scope.launch(Dispatchers.IO) {
                    val folder = playerDiagnosticsDirectory()
                    val output = folder?.resolve("player-compose-frame.png")
                    val saved = frame != null && output != null && runCatching {
                        Files.createDirectories(folder)
                        ImageIO.write(frame, "png", output.toFile())
                    }.getOrDefault(false)
                    PlayerSurfaceTrace.record("${Instant.now()} composeCapture=${if (saved) "saved" else "failed"}")
                }
            }
            true
        }
        focus.addKeyEventDispatcher(dispatcher)
        onDispose { focus.removeKeyEventDispatcher(dispatcher) }
    }
}

private fun playerDiagnosticsDirectory(): Path? =
    System.getenv("LOCALAPPDATA")?.takeIf(String::isNotBlank)?.let { Path.of(it, "amll-into-spw") }

/** Keep a small local sample of the last cover handoffs, with no track names or paths. */
private object PlayerSurfaceTrace {
    private val history = ArrayDeque<String>()

    @Synchronized
    fun record(line: String) {
        val folder = playerDiagnosticsDirectory() ?: return
        if (history.size >= 24) history.removeFirst()
        history.addLast(line)
        runCatching {
            Files.createDirectories(folder)
            Files.writeString(folder.resolve("player-render.log"), history.joinToString("\n", postfix = "\n"))
        }
    }
}
