package io.github.gaboron.amllspw.romanization

import java.text.Normalizer
import java.util.Locale

/** Aligns a supplied line reading to the source, keeping literal text and syllable boundaries. */
internal object KoreanRomanizationAlignment {
    fun match(text: String, readings: List<KoreanReading>, value: String): List<KoreanReading>? {
        if (value.length > 16_384 || '\n' in value || '\r' in value || readings.none { it.annotate }) return null
        val letters = StringBuilder()
        val offsets = mutableListOf<Int>()
        value.forEachIndexed { index, char ->
            val normalized = normalize(char.toString())
            if (normalized.any { it.isLetterOrDigit() && it !in 'a'..'z' && it !in '0'..'9' }) return null
            normalized.filter { it in 'a'..'z' || it in '0'..'9' }.forEach {
                letters.append(it)
                offsets += index
            }
        }
        if (letters.isEmpty()) return null
        val spelled = KoreanReadings.analyze(text, contextual = false)
        val matched = sequenceOf(readings, spelled).firstOrNull { spans ->
            spans.all { span -> normalize(span.roman).all { !it.isLetterOrDigit() || it in 'a'..'z' || it in '0'..'9' } } &&
                spans.joinToString("") { normalize(it.roman).filter(Char::isLetterOrDigit) } == letters.toString()
        } ?: return matchSpacedReading(readings, spelled, value)
        var cursor = 0
        return matched.map { reading ->
            val length = normalize(reading.roman).count(Char::isLetterOrDigit)
            val start = cursor
            cursor += length
            // A normalized ligature must not be split between two source syllables.
            if (cursor < offsets.size && offsets[cursor - 1] == offsets[cursor]) return null
            reading.copy(roman = value.substring(offsets[start], offsets[cursor - 1] + 1))
        }
    }

    // Some lyric sources write one Latin token per Hangul syllable and use their own
    // phonetic spellings (e.g. neun as nen, ryo as lyo, and eo as o).
    private fun matchSpacedReading(
        readings: List<KoreanReading>,
        spelled: List<KoreanReading>,
        value: String,
    ): List<KoreanReading>? {
        val tokens = latinToken.findAll(value).map { it.value }.toList()
        if (tokens.joinToString("").lowercase(Locale.ROOT) != normalize(value).filter(Char::isLetterOrDigit)) return null
        var cursor = 0
        var syllableCount = 0
        var compatibleCount = 0
        val aligned = readings.mapIndexed { index, span ->
            if (!span.annotate) {
                // English words and numbers must occur in the same position and spelling.
                val literal = latinToken.findAll(normalize(span.roman)).map { it.value }.toList()
                val supplied = tokens.subList(cursor, (cursor + literal.size).coerceAtMost(tokens.size))
                if (literal.isEmpty() || literal != supplied.map { it.lowercase(Locale.ROOT) }) return null
                cursor += literal.size
                return@mapIndexed span
            }
            val token = tokens.getOrNull(cursor++) ?: return null
            val syllable = latinSyllable.matchEntire(token.lowercase(Locale.ROOT)) ?: return null
            syllableCount++
            if (compatible(syllable, span.roman) || compatible(syllable, spelled[index].roman)) compatibleCount++
            span.copy(roman = token)
        }
        // Require full token coverage and strong phonetic agreement. Allow occasional
        // irregular spellings only when enough other syllables anchor the reading.
        return aligned.takeIf { cursor == tokens.size && syllableCount >= 3 && compatibleCount * 5 >= syllableCount * 4 }
    }

    private fun compatible(supplied: MatchResult, expected: String): Boolean {
        val target = latinSyllable.matchEntire(expected) ?: return false
        val (_, onset, vowel, coda) = supplied.groupValues
        val (_, targetOnset, targetVowel, targetCoda) = target.groupValues
        return equivalent(onset, targetOnset, onsets) &&
            (vowel == targetVowel || vowel in vowelSpellings[targetVowel].orEmpty()) &&
            equivalent(coda, targetCoda, codas)
    }

    private fun equivalent(supplied: String, expected: String, groups: List<Set<String>>): Boolean =
        supplied == expected || groups.any { supplied in it && expected in it }

    private fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    private val latinToken = Regex("[A-Za-z0-9]+")
    private val latinSyllable = Regex(
        "(g|kk|gg|k|n|d|tt|dd|t|r|l|m|b|pp|bb|p|s|ss|x|j|jj|z|ch|q|c|h)?" +
            "([wy]?(?:ae|eo|eu|oe|ue|ui|ei|a|e|i|o|u))" +
            "(ng|ks|nj|nh|lk|lg|lm|lp|lb|ls|lt|lh|ps|bs|kk|ss|ch|[gkndtrlmbpsjh])?"
    )
    private val onsets = listOf(
        setOf("g", "k", "kk", "gg"), setOf("d", "t", "tt", "dd"), setOf("r", "l"),
        setOf("b", "p", "pp", "bb"), setOf("s", "ss", "x"), setOf("j", "jj", "z"), setOf("ch", "q", "c"),
    )
    private val vowelSpellings = mapOf(
        "ae" to setOf("e", "ei"), "e" to setOf("ae", "ei"), "eo" to setOf("o", "e"),
        "eu" to setOf("e", "u"), "oe" to setOf("we", "e"), "ui" to setOf("i", "e"),
        "yae" to setOf("ye", "yei"), "yeo" to setOf("yo", "ye"), "wo" to setOf("weo"), "we" to setOf("oe", "ei"),
    )
    private val codas = listOf(
        setOf("k", "g", "kk"), setOf("t", "d", "s", "ss", "j", "ch", "h"), setOf("l", "r"), setOf("p", "b", "ps", "bs"),
    )
}
