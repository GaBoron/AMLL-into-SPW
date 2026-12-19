package io.github.gaboron.amllspw.lyrics

class TtmlReader {
    fun read(text: String): LyricDocument? = if (text.length > MAX_CHARS) null else LyricEngine.read(text)

    companion object {
        const val MAX_CHARS = 4_000_000
    }
}

object TtmlWriter {
    fun write(document: LyricDocument): String = document.ttml()
}
