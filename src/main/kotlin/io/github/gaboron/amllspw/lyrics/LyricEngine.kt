package io.github.gaboron.amllspw.lyrics

import com.google.gson.GsonBuilder
import io.github.gaboron.amllspw.core.NativeCore

/** UTF-8 DTOs are for track changes and export only. Frame rendering uses the resulting immutable values. */
internal object LyricEngine {
    init { NativeCore.load() }

    private val json = GsonBuilder().disableHtmlEscaping().create()
    private external fun exchange(request: ByteArray): ByteArray
    external fun awaitingSince(since: Long, now: Long, missing: Boolean, published: Boolean): Long

    private inline fun <reified T> request(op: String, vararg fields: Pair<String, Any>): T {
        val payload = json.toJson(mapOf("op" to op, *fields)).encodeToByteArray()
        return json.fromJson(exchange(payload).decodeToString(), T::class.java)
    }

    // Re-enter the primary constructor for the immutable document's transient derived fields.
    private fun document(op: String, vararg fields: Pair<String, Any>) =
        request<LyricDocument?>(op, *fields)?.copy()

    fun read(text: String) = document("ttml", "text" to text)
    fun local(path: String) = document("local", "path" to path)
    fun languages(path: String) = request<Array<String>>("languages", "path" to path).toList()

    fun host(rows: List<HostRow>, cantonese: Boolean, splitSecondary: Boolean = true) =
        checkNotNull(document("host", "rows" to rows, "cantonese" to cantonese, "split" to splitSecondary))

    fun fromSpl(text: String, duration: Long) =
        checkNotNull(document("spl", "text" to text, "duration" to duration))

    fun split(lines: List<LyricLine>, cantonese: Boolean) =
        request<Array<LyricLine>>("split", "lines" to lines, "cantonese" to cantonese).toList()

    fun original(source: LyricDocument) = checkNotNull(document("original", "document" to source))
    fun prepare(source: LyricDocument, vocals: Boolean, japanese: Boolean, cantonese: Boolean, korean: Boolean,
        languages: List<String>, furigana: Boolean = false): LyricDocument {
        val hasLineRomanization = source.lines.any {
            it.romanization.isNotBlank() && it.romanizationSyllables.isEmpty()
        }
        if (!vocals && !furigana && !japanese && !cantonese && !korean && !hasLineRomanization) return source
        return checkNotNull(document("prepare", "document" to source, "vocals" to vocals, "japanese" to japanese,
            "cantonese" to cantonese, "korean" to korean, "furigana" to furigana, "languages" to languages))
    }

    fun isCantonese(languages: List<String>) = request<Boolean>("cantonese", "languages" to languages)
    fun instrumental(lines: List<LyricLine>) = request<Boolean>("instrumental", "texts" to lines.map { it.text })
    fun write(source: LyricDocument) = request<String>("write", "document" to source)
    fun plain(source: LyricDocument, translations: Boolean, language: String) =
        request<String>("plain", "document" to source, "translations" to translations, "language" to language)
    fun display(lines: List<LyricLine>, language: String) =
        request<Array<DisplayLine>>("display", "lines" to lines, "language" to language).toList()
}

internal data class DisplayLine(val translation: String, val ruby: List<LyricAnnotation>)

internal data class HostRow(val start: Long, val end: Long, val text: String, val secondary: String, val cells: List<LyricWord>)
