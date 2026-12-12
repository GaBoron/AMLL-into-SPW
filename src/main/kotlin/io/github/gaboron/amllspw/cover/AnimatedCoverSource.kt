package io.github.gaboron.amllspw.cover

import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

internal enum class CoverMode(val wireName: String) {
    SLEEVE("sleeve"),
    REPLACE("replace"),
}

internal data class CoverVideo(val path: Path, val format: String, val mode: CoverMode = CoverMode.REPLACE) {
    companion object {
        // The order is the sidecar priority. Select the demuxer explicitly for local video input.
        private val formats = linkedMapOf(
            "mp4" to "mov", "m4v" to "mov", "mov" to "mov",
            "webm" to "matroska", "mkv" to "matroska", "avi" to "avi",
            "ts" to "mpegts", "m2ts" to "mpegts",
        )

        fun from(path: Path, mode: CoverMode = CoverMode.REPLACE): CoverVideo? {
            val format = formats[path.extension] ?: return null
            return if (path.isAbsolute && Files.isRegularFile(path) && Files.isReadable(path))
                CoverVideo(path.normalize(), format, mode) else null
        }

        fun sidecars(audio: Path): List<CoverVideo> = runCatching {
            val absolute = audio.toAbsolutePath().normalize()
            val name = absolute.fileName?.toString() ?: return emptyList()
            val prefix = name.substringBeforeLast('.') + ".cover."
            val directory = absolute.parent ?: return emptyList()
            val ignoreCase = System.getProperty("os.name").startsWith("Windows")
            Files.newDirectoryStream(directory) { it.fileName.toString().startsWith(prefix, ignoreCase) }.use { files ->
                files.mapNotNull(::from).sortedWith(compareBy<CoverVideo> { formats.keys.indexOf(it.path.extension) }
                    .thenBy { it.path.fileName.toString() })
            }
        }.getOrDefault(emptyList())

        private val Path.extension get() = fileName?.toString()?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
    }
}

internal data class AnimatedCoverSource(val audio: Path?, val submitted: CoverVideo?, val revision: Long)
