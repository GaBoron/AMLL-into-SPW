package io.github.gaboron.amllspw.cover

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import io.github.gaboron.amllspw.core.NativeHandle
import java.nio.file.Path
import java.util.Locale

/** Closing from the UI thread interrupts a pending native pipe read. */
internal class CoverVideoDecoder : AutoCloseable {
    @Volatile private var decoder: NativeHandle? = null
    private var closed = false
    private var poster = false
    private val info = IntArray(3)
    val accent get() = info[2]

    @Synchronized
    fun start(executable: Path, video: CoverVideo, still: Boolean, edge: Int = EDGE): Boolean {
        if (closed) return false
        check(decoder == null)
        poster = still
        decoder = NativeHandle(NativeCover.startVideo(executable.toString(), video.path.toString(), still, edge),
            NativeCover::stopVideo)
        return true
    }

    fun readFrame(): ImageBitmap? {
        val rgba = decoder?.access { NativeCover.readRgba(it, poster, info) } ?: return null
        val imageInfo = ImageInfo(info[0], info[1], ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
        return Image.makeRaster(imageInfo, rgba, info[0] * 4).use { it.toComposeImageBitmap() }
    }

    @Synchronized
    override fun close() {
        closed = true
        decoder?.close()
        decoder = null
    }

    companion object {
        const val EDGE = 512
        fun outputEdge(pixels: Float): Int = when {
            pixels <= 128f -> 128
            pixels <= 256f -> 256
            else -> EDGE
        }
    }
}

/** Content-addressed executable cache so plugin upgrades can coexist with a draining decoder. */
internal object CoverFfmpeg {
    val executable: Path? by lazy {
        runCatching { prepare() }.onFailure { AmllLog.warn("无法准备动态封面解码器", it) }.getOrNull()
    }

    private fun prepare(): Path? {
        val os = System.getProperty("os.name").lowercase(Locale.ROOT)
        val windows = os.startsWith("windows")
        if ((!windows && os != "linux") || System.getProperty("os.arch") !in setOf("amd64", "x86_64")) return null
        val platform = if (windows) "windows-x64" else "linux-x64"
        val filename = if (windows) "ffmpeg.exe" else "ffmpeg"
        val resource = "/native/ffmpeg/$platform/$filename"
        val bytes = checkNotNull(javaClass.getResourceAsStream(resource)) { "缺少 $resource" }.use { it.readAllBytes() }
        val home = Path.of(System.getProperty("user.home"))
        val base = if (windows) System.getenv("LOCALAPPDATA")?.let(Path::of) ?: home.resolve("AppData/Local")
            else System.getenv("XDG_CACHE_HOME")?.let(Path::of) ?: home.resolve(".cache")
        return Path.of(NativeCover.installDecoder(base.toAbsolutePath().normalize().toString(), bytes))
    }
}
