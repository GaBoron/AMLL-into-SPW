package io.github.gaboron.amllspw.cover

import java.nio.file.Files
import java.nio.file.Path
import io.github.gaboron.amllspw.nativebridge.NativeCabinet

internal data class CoverVideo(val path: Path, val format: String) {
    companion object {
        // The order is the sidecar priority. Select the demuxer explicitly for local video input.
        private val demuxers = listOf("mov", "mov", "mov", "matroska", "matroska", "avi", "mpegts", "mpegts")
        private fun rank(path: Path): Int =
            NativeCabinet.receipt(33, 4) { text(path.extension) }.getInt()

        fun from(path: Path): CoverVideo? {
            val format = demuxers.getOrNull(rank(path)) ?: return null
            return if (path.isAbsolute && Files.isRegularFile(path) && Files.isReadable(path))
                CoverVideo(path.normalize(), format) else null
        }

        fun sidecars(audio: Path): List<CoverVideo> = runCatching {
            val absolute = audio.toAbsolutePath().normalize()
            val name = absolute.fileName?.toString() ?: return emptyList()
            val prefix = name.substringBeforeLast('.') + ".cover."
            val directory = absolute.parent ?: return emptyList()
            val ignoreCase = System.getProperty("os.name").startsWith("Windows")
            Files.newDirectoryStream(directory) { it.fileName.toString().startsWith(prefix, ignoreCase) }.use { files ->
                files.mapNotNull(::from).sortedWith(compareBy<CoverVideo> { rank(it.path) }
                    .thenBy { it.path.fileName.toString() })
            }
        }.getOrDefault(emptyList())

        private val Path.extension get() = fileName?.toString()?.substringAfterLast('.', "").orEmpty()
    }
}

internal data class AnimatedCoverSource(val audio: Path?, val submitted: CoverVideo?, val revision: Long)
