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
import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.hdr.HdrDisplay
import io.github.gaboron.amllspw.hdr.WindowsHdrDisplay
import io.github.gaboron.amllspw.hdr.WindowsHdrOutput
import io.github.gaboron.amllspw.ui.HdrLyricLayer
import io.github.gaboron.amllspw.ui.LocalPlayerVisible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One owner per lyrics column, outside the outgoing/incoming song crossfade. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun rememberHdrLyrics(enabled: Boolean): HdrLyricLayer? {
    if (!enabled || !LocalPlayerVisible.current || !System.getProperty("os.name").startsWith("Windows")) return null
    val window = LocalAwtWindow.current ?: return null
    var layer by remember(window) { mutableStateOf<HdrLyricLayer?>(null) }
    LaunchedEffect(window) {
        var display: HdrDisplay? = null
        var lastMonitor = 0L
        var refreshAt = 0L
        try {
            if (Native.POINTER_SIZE != 8) return@LaunchedEffect
            val hwnd = Native.getWindowPointer(window) ?: return@LaunchedEffect
            while (window.isDisplayable) {
                val monitor = WindowsHdrDisplay.monitor(hwnd)
                val now = System.nanoTime()
                if (monitor != lastMonitor || now >= refreshAt) {
                    if (monitor != lastMonitor) {
                        layer?.close()
                        layer = null
                        display = null
                    }
                    lastMonitor = monitor
                    val next = withContext(Dispatchers.Default) { WindowsHdrDisplay.read(monitor) }
                    if (display != next || layer?.available == false) {
                        layer?.close()
                        layer = null
                        display = next
                        if (next != null) {
                            // Keep device creation off the UI thread. Retain ownership even if a
                            // cancellation arrives before the dispatcher returns to the composition.
                            var pending: WindowsHdrOutput? = null
                            try {
                                withContext(Dispatchers.Default) { pending = WindowsHdrOutput.open(hwnd) }
                                layer = HdrLyricLayer(next, checkNotNull(pending))
                                pending = null
                                AmllLog.detail { "HDR 歌词已就绪 white=${next.whiteNits} peak=${next.peakNits}" }
                            } finally {
                                pending?.close()
                            }
                        }
                    }
                    refreshAt = now + 3_000_000_000L
                }
                delay(350)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Throwable) {
            AmllLog.warn("无法启用 HDR 歌词，保留普通显示", failure)
        } finally {
            layer?.close()
            layer = null
        }
    }
    return layer
}
