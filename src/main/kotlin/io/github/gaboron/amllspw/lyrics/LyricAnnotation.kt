package io.github.gaboron.amllspw.lyrics

import io.github.gaboron.amllspw.nativebridge.NativeCabinet

/** Authored syllable timing is independent of the base lyric's highlight timing. */
data class LyricSyllable(val text: String, val startMs: Long = 0, val endMs: Long = 0, val timed: Boolean = false)

/** Display annotation over a half-open UTF-16 range; never splits or retimes source words. */
data class LyricAnnotation(val start: Int, val end: Int, val syllables: List<LyricSyllable>, val distribute: Boolean = false) {
    val text: String get() = syllables.joinToString("") { it.text }
}

internal fun LyricLine.rubyAnnotations(): List<LyricAnnotation> = buildList {
    var offset = 0
    for (word in words) {
        if (word.ruby.isNotBlank()) add(LyricAnnotation(offset, offset + word.text.length,
            word.rubySyllables.ifEmpty { listOf(LyricSyllable(word.ruby)) }))
        offset += word.text.length
    }
    addAll(annotations.filter { annotation -> none { it.start < annotation.end && annotation.start < it.end } })
}.filter { it.start >= 0 && it.end <= text.length && it.start < it.end && it.text.isNotBlank() }.sortedBy { it.start }

/** Match authored transliteration by time, without enabling automatic Japanese analysis. */
internal object TimedRomanization {
    fun attach(line: LyricLine): LyricLine {
        if (line.romanizationSyllables.isEmpty() || !line.hasWordTiming) return line
        val offsets = line.words.runningFold(0) { offset, word -> offset + word.text.length }
        val matches = linkedMapOf<Int, MutableList<LyricSyllable>>()
        val timed = line.words.withIndex().filter { it.value.timed && it.value.text.isNotBlank() }
        val assignments = NativeCabinet.receipt(29, line.romanizationSyllables.size * 4) {
            int(timed.size)
            for ((_, word) in timed) { long(word.startMs); long(word.endMs) }
            int(line.romanizationSyllables.size)
            for (syllable in line.romanizationSyllables) { long(syllable.startMs); long(syllable.endMs) }
        }
        for (syllable in line.romanizationSyllables) {
            val index = timed.getOrNull(assignments.getInt())?.index ?: continue
            matches.getOrPut(index) { mutableListOf() }.add(syllable)
        }
        return line.copy(annotations = matches.map { (index, syllables) ->
            LyricAnnotation(offsets[index], offsets[index + 1], syllables)
        })
    }
}
