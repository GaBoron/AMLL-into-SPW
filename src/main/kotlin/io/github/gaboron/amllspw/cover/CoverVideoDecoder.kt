package io.github.gaboron.amllspw.cover

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.io.BufferedInputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale

/** Owns one short-lived decoder process. Close kills a stalled read on the pipe. */
internal class CoverVideoDecoder : AutoCloseable {
    private var closed = false
    private var process: Process? = null

    @Synchronized
    fun start(executable: Path, video: CoverVideo, still: Boolean, edge: Int = EDGE): BufferedInputStream? {
        if (closed) return null
        check(process == null)
        require(edge in 1..EDGE)
        val command = buildList {
            add(executable.toString())
            addAll(listOf("-hide_banner", "-loglevel", "error", "-nostdin", "-filter_threads", "1"))
            if (!still) addAll(listOf("-stream_loop", "-1", "-readrate", "1"))
            addAll(listOf("-protocol_whitelist", "file,pipe", "-f", video.format, "-threads", "2",
                "-max_pixels", "16777216", "-i", video.path.toString(), "-map", "0:V:0", "-an", "-sn", "-dn"))
            val scale = "scale=w='min($edge,iw)':h='min($edge,ih)':force_original_aspect_ratio=decrease:reset_sar=1"
            addAll(listOf("-vf", if (still) scale else "fps=24,$scale"))
            if (still) addAll(listOf("-frames:v", "1"))
            addAll(listOf("-threads", "1", "-c:v", "pam", "-pix_fmt", "rgba", "-f", "image2pipe", "pipe:1"))
        }
        val child = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        process = child
        return child.inputStream.buffered(64 * 1024)
    }

    @Synchronized
    override fun close() {
        closed = true
        process?.destroyForcibly()
        process = null
    }

    companion object {
        const val EDGE = 512
        fun outputEdge(pixels: Float): Int = when {
            pixels <= 128f -> 128
            pixels <= 256f -> 256
            else -> EDGE
        }
    }

    // Each pipe owns its input buffer. Skia copies the bytes into the frame's native image.
    class FrameReader {
        private var pixels = ByteArray(0)

        /** PAM keeps aspect ratio and frame boundaries in the pipe without a second probe process. */
        fun readFrame(input: BufferedInputStream): ImageBitmap? {
            val magic = input.headerLine() ?: return null
            if (magic != "P7") throw IOException("Invalid cover video frame")
            val attributes = mutableMapOf<String, String>()
            repeat(8) {
                val line = input.headerLine() ?: throw IOException("Truncated cover video frame header")
                if (line == "ENDHDR") {
                    val width = attributes["WIDTH"]?.toIntOrNull() ?: 0
                    val height = attributes["HEIGHT"]?.toIntOrNull() ?: 0
                    if (width !in 1..EDGE || height !in 1..EDGE || attributes["DEPTH"] != "4" ||
                        attributes["MAXVAL"] != "255" || attributes["TUPLTYPE"] != "RGB_ALPHA")
                        throw IOException("Invalid cover video frame dimensions or format")
                    val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
                    val bytes = width * height * 4
                    if (pixels.size != bytes) pixels = ByteArray(bytes)
                    if (input.readNBytes(pixels, 0, bytes) != bytes) throw IOException("Truncated cover video frame")
                    return Image.makeRaster(info, pixels, width * 4).use { it.toComposeImageBitmap() }
                }
                val separator = line.indexOf(' ')
                if (separator > 0) attributes[line.substring(0, separator)] = line.substring(separator + 1)
            }
            throw IOException("Invalid cover video frame header")
        }

        private fun BufferedInputStream.headerLine(): String? {
            val line = StringBuilder()
            repeat(96) {
                when (val byte = read()) {
                    -1 -> return if (line.isEmpty()) null else throw IOException("Truncated cover video frame header")
                    10 -> return line.toString()
                    else -> line.append(byte.toChar())
                }
            }
            throw IOException("Cover video frame header is too long")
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
        fun fingerprint(data: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))
        val digest = fingerprint(bytes)
        val home = Path.of(System.getProperty("user.home"))
        val base = if (windows) System.getenv("LOCALAPPDATA")?.let(Path::of) ?: home.resolve("AppData/Local")
            else System.getenv("XDG_CACHE_HOME")?.let(Path::of) ?: home.resolve(".cache")
        val directory = base.resolve("AMLL into SPW/video/$platform/$digest")
        val output = directory.resolve(filename)
        if (!Files.isRegularFile(output) || Files.size(output) != bytes.size.toLong() ||
            fingerprint(Files.readAllBytes(output)) != digest) {
            Files.createDirectories(directory)
            val pending = Files.createTempFile(directory, "ffmpeg-", ".pending")
            Files.write(pending, bytes)
            if (!windows) Files.setPosixFilePermissions(pending, PosixFilePermissions.fromString("rwx------"))
            try {
                Files.move(pending, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(pending, output, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        return output.takeIf(Files::isExecutable)
    }
}
