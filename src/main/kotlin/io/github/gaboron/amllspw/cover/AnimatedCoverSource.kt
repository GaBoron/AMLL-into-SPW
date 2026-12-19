package io.github.gaboron.amllspw.cover

import java.nio.file.Path

internal enum class CoverMode(val wireName: String) {
    SLEEVE("sleeve"),
    REPLACE("replace"),
}

internal data class CoverVideo(val path: Path, val format: String, val mode: CoverMode = CoverMode.REPLACE) {
    companion object {
        fun from(path: Path, mode: CoverMode = CoverMode.REPLACE): CoverVideo? =
            NativeCover.formatVideo(path.normalize().toString())?.let { CoverVideo(path.normalize(), it, mode) }

        fun sidecars(audio: Path): List<CoverVideo> =
            NativeCover.sidecars(audio.toAbsolutePath().normalize().toString()).asList().chunked(2) {
                CoverVideo(Path.of(it[0]), it[1])
            }
    }
}

internal data class AnimatedCoverSource(val audio: Path?, val submitted: CoverVideo?, val revision: Long)
