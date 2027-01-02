package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.core.NativeHandle
import io.github.gaboron.amllspw.lyrics.LyricWord

/** One cached row handle per layout; output packs progresses, peak glows and glyph transforms. */
internal class WordAnimation(words: List<LyricWord>, counts: IntArray, background: Boolean) {
    private val wordCount = words.size
    private val offsets = IntArray(wordCount)
    private val handle: NativeHandle?
    private val output: FloatArray
    private var stamp = Long.MIN_VALUE
    private var cachedLevel = LEVEL_NONE

    init {
        val input = LongArray(wordCount * 6)
        var cursor = wordCount * 2
        words.forEachIndexed { i, word ->
            offsets[i] = cursor
            cursor += counts[i] * 5
            val at = i * 6
            input[at] = word.startMs
            input[at + 1] = word.endMs
            input[at + 2] = if (word.timed) 1 else 0
            input[at + 3] = if (word.text.trim().length in 2..7 || eastAsian.containsMatchIn(word.text)) 1 else 0
            input[at + 4] = counts[i].toLong()
            input[at + 5] = (if (word.ruby.isNotEmpty()) word.ruby.codePointCount(0, word.ruby.length) else counts[i]).toLong()
        }
        handle = if (wordCount == 0) null else NativeHandle(NativeTime.createWords(input, background), NativeTime::dropWords)
        output = FloatArray(cursor)
    }

    fun frame(ms: Long, includeTransforms: Boolean = true): WordAnimation {
        val required = if (includeTransforms) LEVEL_FULL else LEVEL_PROGRESS
        if (stamp != ms || cachedLevel < required) {
            handle?.access { NativeTime.words(it, ms, includeTransforms, output) }
            stamp = ms
            cachedLevel = required
        }
        return this
    }
    fun progress(index: Int): Float {
        check(cachedLevel >= LEVEL_PROGRESS) { "Word frame has not been computed yet" }
        return output[index]
    }
    fun peakGlow(index: Int): Float {
        check(cachedLevel == LEVEL_FULL) { "Word transforms were not requested for this frame" }
        return output[wordCount + index]
    }
    fun transformOffset(index: Int, glyph: Int): Int {
        check(cachedLevel == LEVEL_FULL) { "Word transforms were not requested for this frame" }
        return offsets[index] + glyph * 5
    }
    fun liftEm(offset: Int): Float = output[offset]
    fun scale(offset: Int): Float = output[offset + 1]
    fun shiftXEm(offset: Int): Float = output[offset + 2]
    fun glow(offset: Int): Float = output[offset + 3]
    fun blurEm(offset: Int): Float = output[offset + 4]
    fun transform(index: Int, glyph: Int): Transform {
        val at = transformOffset(index, glyph)
        return Transform(output[at], output[at + 1], output[at + 2], output[at + 3], output[at + 4])
    }
    data class Transform(val liftEm: Float = 0f, val scale: Float = 1f, val shiftXEm: Float = 0f,
        val glow: Float = 0f, val blurEm: Float = 0f)
    companion object {
        private const val LEVEL_NONE = 0
        private const val LEVEL_PROGRESS = 1
        private const val LEVEL_FULL = 2
        private val eastAsian = Regex("""[\p{IsHan}\p{IsHiragana}\p{IsKatakana}\p{IsHangul}]""")
    }
}
