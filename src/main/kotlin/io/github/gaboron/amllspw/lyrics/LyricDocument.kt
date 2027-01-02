package io.github.gaboron.amllspw.lyrics

/** One authored translation alternative, with an optional BCP 47 language tag. */
data class LyricTranslation(val language: String, val text: String)

data class LyricWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val timed: Boolean = true,
    val ruby: String = "",
    val rubySyllables: List<LyricSyllable> = emptyList(),
)

data class LyricLine(
    val startMs: Long,
    val endMs: Long,
    val words: List<LyricWord>,
    val translation: String = "",
    val romanization: String = "",
    val agent: String = "",
    val background: Boolean = false,
    val duet: Boolean = false,
    val group: Int = 0,
    val section: String = "",
    val romanizationSyllables: List<LyricSyllable> = emptyList(),
    val annotations: List<LyricAnnotation> = emptyList(),
    val romanizationAbove: Boolean = false,
    val translationVariants: List<LyricTranslation> = emptyList(),
    val furigana: List<LyricAnnotation> = emptyList(),
) {
    val text: String get() = words.joinToString("") { it.text }
    val hasWordTiming: Boolean get() = words.any { it.timed }
    fun active(timeMs: Long): Boolean = timeMs >= startMs && timeMs < endMs
}

data class LyricDocument(
    val lines: List<LyricLine>,
    val origin: Origin,
    val originalTtml: String? = null,
    val metadata: List<LyricMetadata> = emptyList(),
    val source: LyricSource = if (origin == Origin.HOST) LyricSource.HOST else LyricSource.UNKNOWN,
    val cantonese: Boolean = false,
) {
    enum class Origin { TTML, HOST, LRC, EMPTY }
    @Transient val durationMs = lines.maxOfOrNull { it.endMs } ?: 0L

    // Presentation copies can change artwork without changing the document.
    @delegate:Transient private val encoded by lazy { originalTtml ?: LyricEngine.write(this) }
    @delegate:Transient internal val instrumental by lazy { LyricEngine.instrumental(lines) }
    @delegate:Transient internal val japanese by lazy { computeIsJapanese(this) }
    internal fun ttml(): String = encoded

    // Layout, sharing and font changes consume the same batch. Never cross JNI in a row painter.
    @Transient private var display: Pair<String, List<DisplayLine>>? = null

    @Synchronized
    internal fun displayLines(language: String = TranslationSelection.DEFAULT_LANGUAGE): List<DisplayLine> {
        display?.takeIf { it.first == language }?.let { return it.second }
        val rows = if (lines.all { it.translationVariants.isEmpty() && it.annotations.isEmpty() &&
                it.words.none { word -> word.ruby.isNotEmpty() } }) {
            lines.map { DisplayLine(it.translation, emptyList()) }
        } else LyricEngine.display(lines, language)
        display = language to rows
        return rows
    }

    fun plainText(includeTranslation: Boolean = false, translationLanguage: String = TranslationSelection.DEFAULT_LANGUAGE) =
        LyricEngine.plain(this, includeTranslation, translationLanguage)

    companion object { val EMPTY = LyricDocument(emptyList(), Origin.EMPTY) }
}

internal fun LyricDocument.originalLyrics() = LyricEngine.original(this)

internal object InstrumentalLyrics {
    fun matches(document: LyricDocument) = document.instrumental
}
