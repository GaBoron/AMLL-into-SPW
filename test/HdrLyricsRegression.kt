package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.Color
import com.sun.jna.Native
import com.sun.jna.Pointer
import io.github.gaboron.amllspw.hdr.HdrDisplay
import io.github.gaboron.amllspw.hdr.HdrLyricRaster
import io.github.gaboron.amllspw.hdr.HdrOutput
import io.github.gaboron.amllspw.hdr.HdrTargetUnavailable
import io.github.gaboron.amllspw.hdr.WindowsHdrDisplay
import io.github.gaboron.amllspw.hdr.WindowsHdrOutput
import io.github.gaboron.amllspw.host.hdrCanvasHandle
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.HdrLyricLayer
import io.github.gaboron.amllspw.ui.LyricTypography
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.NativeLyricsSurface
import io.github.gaboron.amllspw.ui.RenderOptions
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Pixmap
import org.jetbrains.skia.Rect
import java.awt.EventQueue
import kotlin.math.abs

private fun Pixmap.component(x: Int, y: Int, channel: Int): Float =
    java.lang.Float.float16ToFloat(Pointer(addr).getShort(y.toLong() * rowBytes + x * 8L + channel * 2L))

internal fun verifyHdrLyrics() {
    val display = HdrDisplay(1, 160f, 1000f)
    check(RenderOptions().requestsHdr && !RenderOptions().brightHdrLyrics)
    check(!RenderOptions(hdrLyrics = false).requestsHdr)
    check(RenderOptions(hdrLyrics = false, brightHdrLyrics = true).requestsHdr)
    check(display.copy(peakNits = 180f).lyricLevel(false) == 2.25f)
    HdrLyricRaster(32, 240).use { strip ->
        strip.draw(0, 240f, display.lyricLevel(true), { canvas ->
            Paint().use { paint ->
                paint.color = 0xffff8000.toInt()
                canvas.drawRect(Rect.makeWH(8f, 240f), paint)
                paint.color = 0x7affffff
                canvas.drawRect(Rect.makeLTRB(8f, 0f, 16f, 240f), paint)
            }
        }) { pixels ->
            check(pixels.info.colorType == ColorType.RGBA_F16)
            check(pixels.component(3, 80, 0) == 12.5f) { "HDR clipped at SDR white" }
            check(abs(pixels.component(3, 80, 1) - 2.698f) < .01f) { "sRGB must be linearized before scaling" }
            check(pixels.component(3, 80, 2) == 0f && pixels.component(3, 80, 3) == 1f)
            check(pixels.component(3, 0, 0) < .01f && pixels.component(3, 239, 0) < .01f)
            check(pixels.component(12, 80, 0) == 0f && pixels.component(12, 80, 3) == 0f)
            check(pixels.component(23, 80, 0) == 0f && pixels.component(23, 80, 3) == 0f)
        }
        strip.draw(0, 240f, 2f, {}) { check(it.component(3, 80, 3) == 0f) { "Stale ink after seek" } }
    }
    verifyHdrSong(display)
    if (System.getenv("AMLL_TEST_WINDOWS_HDR") == "1") verifyWindowsPresentation()
    println("HDR lyrics: floating-point levels, transparency, word highlighting and priority passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyHdrSong(display: HdrDisplay) {
    val line = LyricLine(0, 20_000, listOf(LyricWord("MMMMMMMM", 0, 500), LyricWord("MMMM", 15_000, 20_000)))
    val song = LyricsPresentation(trackKey = "hdr", document = LyricDocument(listOf(line), LyricDocument.Origin.TTML))
    val options = mutableStateOf(RenderOptions(reducedMotion = true, glow = false,
        hideFooter = true, typography = LyricTypography(fontSizeSp = 32)))
    val foreground = mutableStateOf(Color.White)
    val position = mutableStateOf(2_000L)
    var peak = 0f
    var blue = 0f
    var colored = false
    var lit = 0
    var hidden = true
    val layer = HdrLyricLayer(display, object : HdrOutput {
        override fun present(x: Int, y: Int, pixels: Pixmap) {
            hidden = false
            peak = 0f
            blue = 0f
            lit = 0
            colored = false
            for (row in 0 until pixels.info.height step 2) for (col in 0 until pixels.info.width step 2) {
                val red = pixels.component(col, row, 0)
                val b = pixels.component(col, row, 2)
                if (red > 10f) lit++
                if (abs(red - b) > 2f) colored = true
                peak = maxOf(peak, red)
                blue = maxOf(blue, b)
            }
        }
        override fun hide() { hidden = true }
        override fun close() = hide()
    })
    val scene = ImageComposeScene(width = 560, height = 280) {
        NativeLyricsSurface(song, options.value, Modifier.fillMaxSize(), { position.value }, {}, true,
            onSeekGeneration = { position.value }, foregroundColor = foreground.value, adaptiveInk = true,
            hdr = if (options.value.requestsHdr) layer else null)
    }
    try {
        var time = 0L
        fun frame() = scene.render(time.also { time += 50_000_000L }).close()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (hidden) {
            frame()
            check(System.nanoTime() < deadline) { "Missing HDR lyrics" }
            Thread.sleep(5)
        }
        check(abs(peak - 2.7f) < .01f) { "Normal HDR peak $peak" }
        foreground.value = Color.Black
        options.value = options.value.copy(hdrLyrics = false, brightHdrLyrics = true, coloredLyrics = true)
        frame()
        check(peak == 12.5f && blue == peak && !colored) { "Peak white must override dark ink and disabled normal HDR" }
        val firstWord = lit
        position.value = 19_900L
        frame()
        check(lit > firstWord * 1.25f) { "Unsung letters already at peak brightness" }
        options.value = options.value.copy(rainbowLyrics = true)
        frame()
        check(colored && peak > 10f && blue > 10f) { "Rainbow must retain the light palette" }
        options.value = options.value.copy(hdrLyrics = true, brightHdrLyrics = false, rainbowLyrics = false)
        foreground.value = Color.Red
        frame()
        check(abs(peak - 2.7f) < .01f && blue == 0f) { "Normal ink was not restored" }
        options.value = options.value.copy(hdrLyrics = false)
        frame()
        check(hidden) { "Disabling both switches left an HDR visual behind" }
    } finally {
        scene.close()
        layer.close()
    }
    check(hidden)
}

// Opt in on a Windows desktop with hardware D3D11. The test HWND never becomes visible.
private fun verifyWindowsPresentation() {
    lateinit var window: ComposeWindow
    EventQueue.invokeAndWait {
        window = ComposeWindow()
    }
    try {
        lateinit var hwnd: Pointer
        lateinit var canvas: Pointer
        EventQueue.invokeAndWait {
            window.setBounds(32, 32, 480, 320)
            window.addNotify()
            window.validate()
            hwnd = Native.getWindowPointer(window)
            canvas = checkNotNull(hdrCanvasHandle(window))
        }
        val monitor = WindowsHdrDisplay.monitor(hwnd)
        check(monitor != 0L)
        println("Windows output: ${WindowsHdrDisplay.read(monitor) ?: "SDR or no headroom"}")
        // Keep the host's topmost target alive while the plugin opens and reopens.
        WindowsHdrOutput.open(hwnd).use { host ->
            verifySwapChain(host)
            WindowsHdrOutput.open(canvas).use {
                val failure = runCatching { WindowsHdrOutput.open(hwnd, canvas).close() }.exceptionOrNull()
                check(failure is HdrTargetUnavailable) { "Both targets are occupied, expected a retryable failure" }
            }
            repeat(2) {
                WindowsHdrOutput.open(hwnd, canvas).use(::verifySwapChain)
            }
        }
    } finally { EventQueue.invokeAndWait { window.dispose() } }
}

private fun verifySwapChain(output: HdrOutput) {
    for (width in listOf(128, 320, 128)) HdrLyricRaster(width, 128).use { strip ->
        strip.draw(0, 128f, 12.5f, { it.clear(-1) }) { pixels ->
            output.present(10, 15, pixels)
            output.present(20, 40, pixels)
            output.hide()
        }
    }
}
