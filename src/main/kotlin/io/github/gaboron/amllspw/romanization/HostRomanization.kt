package io.github.gaboron.amllspw.romanization

/** Checks supplied Japanese readings without enabling generated display annotations. */
internal object HostRomanization {
    fun matches(text: String, readings: List<JapaneseReading>, value: String): Boolean {
        if (value.none { it in 'a'..'z' || it in 'A'..'Z' } || value.any {
                when (Character.UnicodeScript.of(it.code)) {
                    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
                    Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
                    else -> false
                }
            }) return false
        if (RomanizationAlignment.match(readings, value) != null) return true
        if (matchesPhoneticSpelling(readings, value)) return true
        val partial = PartialRomanizationAlignment.align(text, readings, value)
        val matched = RomanizationAlignment.normalize(partial.filterNot { it.distribute }.joinToString("") { it.text }).text.length
        var remaining = RomanizationAlignment.normalize(value).text
        val length = remaining.length
        // Literal names such as Daily / AiSS do not receive ruby and are not mismatched readings.
        readings.filterNot { it.annotate }.forEach { reading ->
            val literal = RomanizationAlignment.normalize(reading.roman).text
            val at = remaining.indexOf(literal)
            if (literal.isNotEmpty() && at >= 0) remaining = remaining.removeRange(at, at + literal.length)
        }
        val literal = length - remaining.length
        // Require substantial phonetic agreement; ordinary Latin-script translations stay below.
        return matched >= 4 && (matched >= remaining.length * .65f || matched + literal >= length * .7f)
    }

    // Approximate transcripts often preserve vowels even when consonants and
    // word boundaries differ. Never use the similarity score for ruby offsets.
    fun matchesPhoneticSpelling(
        readings: List<JapaneseReading>,
        value: String,
        establishedColumn: Boolean = false,
    ): Boolean {
        if (readings.isEmpty() || readings.any { !it.annotate || it.roman.isBlank() } ||
            value.length > 4096 || '\n' in value
        ) return false
        val tokens = value.lowercase().split(punctuation).filter(String::isNotEmpty)
        if (tokens.size < 3 || tokens.any { !latinToken.matches(it) }) return false
        val actual = tokens.joinToString("")
        val expected = readings.joinToString("") { it.roman }
        // Bound quadratic work and reject weak evidence from short phrases.
        if (actual.length !in 6..512 || expected.length !in 6..512) return false
        val vowels = expected.filter { it in "aeiou" }
        val supplied = actual.filter { it in "aeiou" }
        if (minOf(vowels.length, supplied.length) < 4) return false
        // Only relax vowel agreement for long lines in a known reading column.
        val tolerance = if (establishedColumn) minOf(vowels.length, supplied.length) / 7 else 0
        if (!withinDistance(vowels, supplied, tolerance)) return false
        val percent = if (establishedColumn) 40 else 30
        return withinDistance(expected, actual, maxOf(expected.length, actual.length) * percent / 100)
    }

    private fun withinDistance(a: String, b: String, limit: Int): Boolean {
        if (limit == 0) return a == b
        if (kotlin.math.abs(a.length - b.length) > limit) return false
        val costs = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            var diagonal = costs[0]
            costs[0] = i + 1
            for (j in b.indices) {
                val above = costs[j + 1]
                costs[j + 1] = if (a[i] == b[j]) diagonal else 1 + minOf(diagonal, above, costs[j])
                diagonal = above
            }
        }
        return costs.last() <= limit
    }

    private val punctuation = Regex("[\\p{P}\\s\\p{Zs}]+")
    private val latinToken = Regex("[a-z]+")
}
