package io.github.gaboron.amllspw.lyrics

/** Final display mode for Japanese ruby annotations, independent of authored vs generated origin. */
internal enum class JapaneseRubyMode(
    val key: String,
    val showRoman: Boolean,
    val showFurigana: Boolean,
) {
    OFF("off", false, false),
    ROMAN("roman", true, false),
    FURIGANA("furigana", false, true),
    BOTH("both", true, true);

    companion object {
        val DEFAULT = ROMAN

        fun fromFlags(showRoman: Boolean, showFurigana: Boolean) = when {
            showRoman && showFurigana -> BOTH
            showRoman -> ROMAN
            showFurigana -> FURIGANA
            else -> OFF
        }

        fun fromPreference(raw: String?): JapaneseRubyMode =
            entries.firstOrNull { it.key == raw } ?: DEFAULT

        fun migrate(
            automaticJapaneseRuby: Boolean,
            automaticFurigana: Boolean,
            romanization: Boolean,
        ) = fromFlags(
            showRoman = automaticJapaneseRuby || (!automaticFurigana && romanization),
            showFurigana = automaticFurigana,
        )
    }
}

internal data class RubyVisibility(val showRoman: Boolean, val showFurigana: Boolean)

private fun hasHan(text: String) = text.codePoints().anyMatch { c ->
    c == '〇'.code ||
        c in 0x3400..0x4dbf ||
        c in 0x4e00..0x9fff ||
        c in 0xf900..0xfaff ||
        c in 0x20000..0x323af
}

private fun hasHangul(text: String) = text.any { c ->
    c in '가'..'힣' || c in '\u1100'..'\u11ff' || c in '\u3130'..'\u318f'
}

private fun hasKana(text: String) = text.any { c ->
    c in 'ぁ'..'ゖ' || c in 'ァ'..'ヺ' || c in 'ｦ'..'ﾝ'
}

private fun isJapaneseLanguageTag(raw: String): Boolean {
    val sep = raw.indexOfAny(charArrayOf('-', '_'))
    val primary = if (sep >= 0) raw.substring(0, sep) else raw
    return primary.equals("ja", ignoreCase = true) || primary.equals("jpn", ignoreCase = true)
}

internal fun computeIsJapanese(document: LyricDocument): Boolean {
    if (document.cantonese) return false
    val hasTag = document.metadata.any { meta ->
        meta.key == "language" && meta.values.any(::isJapaneseLanguageTag)
    }
    return hasTag || document.lines.any { line -> line.words.any { word -> hasKana(word.text) } }
}

/** Match the native lyric engine's language classification so generation and display stay aligned. */
internal fun LyricDocument.isJapanese(): Boolean = japanese

internal fun lineRubyVisibility(
    document: LyricDocument,
    line: LyricLine,
    japaneseRubyMode: JapaneseRubyMode,
    romanization: Boolean,
    hasAuthoredKana: Boolean = false,
): RubyVisibility {
    val text = line.text
    val ko = hasHangul(text)
    val kanji = hasHan(text)
    val kana = hasKana(text)
    // Pure-kanji lines without language metadata can still carry authored kana ruby.
    val isJapaneseLine = !ko && document.isJapanese() && (kanji || kana)
    return RubyVisibility(
        showRoman = romanization && (!isJapaneseLine || japaneseRubyMode.showRoman),
        showFurigana = japaneseRubyMode.showFurigana && (isJapaneseLine || (!ko && hasAuthoredKana)),
    )
}
