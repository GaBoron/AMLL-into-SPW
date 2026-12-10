package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.nativebridge.NativeCabinet
import java.nio.ByteBuffer

/** JVM extracts Unicode metadata once; Rust evaluates the original AMLL animation curves. */
internal object WordAnimation {
    data class Transform(val liftEm: Float = 0f, val scale: Float = 1f, val shiftXEm: Float = 0f, val glow: Float = 0f, val blurEm: Float = 0f)

    fun progress(word: LyricWord, timeMs: Long): Float = if (word.timed)
        ((timeMs - word.startMs).toFloat() / (word.endMs - word.startMs).coerceAtLeast(1)).coerceIn(0f, 1f) else 1f

    fun floatLift(word: LyricWord, timeMs: Long, background: Boolean): Float =
        Prepared(word, background, false, 1).sample(timeMs, 0, false).getFloat()

    fun evaluate(word: LyricWord, timeMs: Long, background: Boolean, lastWord: Boolean, character: Int = 0, characters: Int = 1): Transform =
        Prepared(word, background, lastWord, characters).evaluate(timeMs, character)

    class Prepared(private val word: LyricWord, private val background: Boolean, private val lastWord: Boolean, private val characters: Int) {
        private val duration = (word.endMs - word.startMs).coerceAtLeast(1).toFloat()
        private val cjk = word.text.codePoints().anyMatch {
            when (Character.UnicodeScript.of(it)) {
                Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
                else -> false
            }
        }
        private val eligible = cjk || word.text.trim().length in 2..7
        private val anchor = maxOf(1, if (word.ruby.isNotEmpty()) word.ruby.codePointCount(0, word.ruby.length) else characters)
        val peakGlow: Float by lazy {
            if (!word.timed || !eligible || duration < 1000f) 0f else sample(word.startMs, 0, true).getFloat(20)
        }

        internal fun sample(timeMs: Long, character: Int, emphasize: Boolean): ByteBuffer =
            NativeCabinet.receipt(26, 24) {
                float(duration); float((timeMs - word.startMs).toFloat()); bool(word.timed)
                bool(background); bool(lastWord); bool(emphasize && eligible)
                int(anchor); int(characters); int(character)
            }

        fun evaluate(timeMs: Long, character: Int): Transform {
            if (!word.timed) return Transform()
            val reply = sample(timeMs, character, true)
            return Transform(reply.getFloat(), reply.getFloat(), reply.getFloat(), reply.getFloat(), reply.getFloat())
        }
    }
}
