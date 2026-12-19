package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.lyrics.LyricWord

/** One JNI call per visible row. The atlas reads all grapheme transforms from the same frame. */
internal class WordAnimation(words: List<LyricWord>, counts: IntArray, private val background: Boolean) {
    private val input = LongArray(words.size * 6)
    private val offsets = IntArray(words.size)
    private val output: FloatArray
    private var stamp = Long.MIN_VALUE

    init {
        var cursor = 0
        words.forEachIndexed { i, word ->
            offsets[i] = cursor
            cursor += 2 + counts[i] * 5
            val at = i * 6
            input[at] = word.startMs
            input[at + 1] = word.endMs
            input[at + 2] = if (word.timed) 1 else 0
            input[at + 3] = if (word.text.trim().length in 2..7 || eastAsian.containsMatchIn(word.text)) 1 else 0
            input[at + 4] = counts[i].toLong()
            input[at + 5] = (if (word.ruby.isNotEmpty()) word.ruby.codePointCount(0, word.ruby.length) else counts[i]).toLong()
        }
        output = FloatArray(cursor)
    }

    fun frame(ms: Long): WordAnimation {
        if (stamp != ms) {
            NativeTime.words(input, ms, background, output)
            stamp = ms
        }
        return this
    }
    fun progress(index: Int) = output[offsets[index]]
    fun peakGlow(index: Int) = output[offsets[index] + 1]
    fun transform(index: Int, glyph: Int): Transform {
        val at = offsets[index] + 2 + glyph * 5
        return Transform(output[at], output[at + 1], output[at + 2], output[at + 3], output[at + 4])
    }
    data class Transform(val liftEm: Float = 0f, val scale: Float = 1f, val shiftXEm: Float = 0f,
        val glow: Float = 0f, val blurEm: Float = 0f)
    companion object {
        private val eastAsian = Regex("""[\p{IsHan}\p{IsHiragana}\p{IsKatakana}\p{IsHangul}]""")
    }
}
