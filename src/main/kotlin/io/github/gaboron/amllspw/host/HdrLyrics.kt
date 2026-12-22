package io.github.gaboron.amllspw.host

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.LocalAwtWindow
import com.sun.jna.Native
import com.sun.jna.Pointer
import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.hdr.HdrDisplay
import io.github.gaboron.amllspw.hdr.HdrTargetUnavailable
import io.github.gaboron.amllspw.hdr.WindowsHdrDisplay
import io.github.gaboron.amllspw.hdr.WindowsHdrOutput
import io.github.gaboron.amllspw.ui.HdrLyricLayer
import io.github.gaboron.amllspw.ui.LocalPlayerVisible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.skiko.SkiaLayer
import java.awt.Container
import java.awt.Window
import javax.swing.RootPaneContainer

/** Only a full-window Skia surface shares the origin of Compose's boundsInWindow(). */
internal fun hdrCanvasHandle(window: Window): Pointer? {
    val content = (window as? RootPaneContainer)?.contentPane ?: return null
    val size = content.size
    fun findLayer(parent: Container): SkiaLayer? = parent.components.firstNotNullOfOrNull { child ->
        when {
            child !is Container || !child.isVisible || !child.isDisplayable -> null
            child.x != 0 || child.y != 0 || child.size != size -> null
            child is SkiaLayer -> child
            else -> findLayer(child)
        }
    }
    val canvas = findLayer(content)?.canvas?.takeIf { it.isDisplayable && it.isVisible } ?: return null
    return Native.getComponentPointer(canvas)
}

private data class HdrTarget(val display: HdrDisplay, val window: Pointer, val canvas: Pointer?)

private suspend fun HdrTarget.openLayer(): HdrLyricLayer {
    // Keep device creation off the UI thread. Cancellation can arrive after open
    // succeeds but before the dispatcher hands ownership back to the composition.
    var pending: WindowsHdrOutput? = null
    try {
        withContext(Dispatchers.Default) { pending = WindowsHdrOutput.open(window, canvas) }
        return HdrLyricLayer(display, checkNotNull(pending)).also { pending = null }
    } finally {
        pending?.close()
    }
}

/** One owner per lyrics column, outside the outgoing/incoming song crossfade. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun rememberHdrLyrics(enabled: Boolean): HdrLyricLayer? {
    if (!enabled || !LocalPlayerVisible.current || !System.getProperty("os.name").startsWith("Windows")) return null
    val window = LocalAwtWindow.current ?: return null
    var layer by remember(window) { mutableStateOf<HdrLyricLayer?>(null) }
    LaunchedEffect(window) {
        var target: HdrTarget? = null
        var failed = false
        var lastMonitor = 0L
        var refreshAt = 0L

        fun releaseLayer() {
            layer?.close()
            layer = null
            target = null
        }

        suspend fun refresh(hwnd: Pointer, monitor: Long) {
            val display = withContext(Dispatchers.Default) { WindowsHdrDisplay.read(monitor) }
            val next = display?.let { HdrTarget(it, hwnd, hdrCanvasHandle(window)) }
            if (next == target && layer?.available != false) return
            releaseLayer()
            if (next == null) return
            layer = next.openLayer()
            failed = false
            target = next
            AmllLog.detail { "HDR 歌词已就绪 white=${next.display.whiteNits} peak=${next.display.peakNits}" }
        }

        try {
            if (Native.POINTER_SIZE != 8) return@LaunchedEffect
            while (window.isDisplayable) {
                val hwnd = Native.getWindowPointer(window) ?: return@LaunchedEffect
                val monitor = WindowsHdrDisplay.monitor(hwnd)
                if (monitor != lastMonitor || System.nanoTime() >= refreshAt) {
                    if (monitor != lastMonitor) releaseLayer()
                    lastMonitor = monitor
                    try {
                        refresh(hwnd, monitor)
                    } catch (failure: HdrTargetUnavailable) {
                        if (!failed) io.github.gaboron.amllspw.telemetry.Telemetry.fault(
                            io.github.gaboron.amllspw.telemetry.Fault.hdr_init_fail, io.github.gaboron.amllspw.telemetry.Fallback.hdr_canvas)
                        failed = true
                        // A departing page may still own the visual. Leave SDR in
                        // place and retry at the next display poll.
                        AmllLog.warn("HDR 歌词绑定失败，稍后重试 ${failure.status}", failure)
                    }
                    refreshAt = System.nanoTime() + 3_000_000_000L
                }
                delay(350)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Throwable) {
            if (!failed) io.github.gaboron.amllspw.telemetry.Telemetry.fault(
                io.github.gaboron.amllspw.telemetry.Fault.hdr_init_fail, io.github.gaboron.amllspw.telemetry.Fallback.hdr_canvas)
            AmllLog.warn("无法启用 HDR 歌词，保留普通显示", failure)
        } finally {
            releaseLayer()
        }
    }
    return layer
}
