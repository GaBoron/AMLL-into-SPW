package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.core.NativeCore

internal data class BreakToken(val text: String, val width: Double, val isSpace: Boolean = text.isBlank())

internal object BalancedLineBreaks {
    init { NativeCore.load() }

    private external fun solve(advances: DoubleArray, markers: IntArray, width: Double): IntArray

    fun calculate(tokens: List<BreakToken>, width: Double, cjkBoundaries: Set<Int>): IntArray {
        var offset = 0
        val flags = IntArray(tokens.size) { index ->
            val token = tokens[index]
            offset += token.text.length
            (token.text.lastOrNull()?.code ?: 0) or (if (token.isSpace) 0x10000 else 0) or
                (if (offset in cjkBoundaries) 0x20000 else 0)
        }
        return solve(DoubleArray(tokens.size) { tokens[it].width }, flags, width)
    }
}
