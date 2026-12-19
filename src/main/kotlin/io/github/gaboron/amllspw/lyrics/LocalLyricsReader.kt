package io.github.gaboron.amllspw.lyrics

import java.nio.file.Path

class LocalLyricsReader {
    fun readTtml(audio: Path): LyricDocument? = LyricEngine.local(audio.toAbsolutePath().toString())
}

internal class AudioLanguageReader {
    fun read(audio: Path): List<String> = LyricEngine.languages(audio.toAbsolutePath().toString())
}
