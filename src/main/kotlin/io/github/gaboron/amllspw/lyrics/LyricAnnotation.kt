package io.github.gaboron.amllspw.lyrics

/** Authored syllable timing is independent of the base lyric's highlight timing. */
data class LyricSyllable(val text: String, val startMs: Long = 0, val endMs: Long = 0, val timed: Boolean = false)

/** Display annotation over a half-open UTF-16 range. */
data class LyricAnnotation(
    val start: Int,
    val end: Int,
    val syllables: List<LyricSyllable>,
    val distribute: Boolean = false,
    val generated: Boolean = false,
) {
    internal val authoredRomanization: Boolean get() = !generated && syllables.any { syllable ->
        syllable.text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }
    }

    internal val authoredKana: Boolean get() = !generated && !authoredRomanization && syllables.any { syllable ->
        syllable.text.any {
            val script = Character.UnicodeScript.of(it.code)
            script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA
        }
    }

    val text: String get() = syllables.joinToString("") { it.text }
}
