// SPDX-License-Identifier: MIT
// Oklab conversion matrices: Copyright (c) 2020 Björn Ottosson; see native/rust-core/src/color.rs.
package io.github.gaboron.amllspw.cover

import io.github.gaboron.amllspw.nativebridge.NativeCabinet
import kotlin.math.atan2
import kotlin.math.hypot

internal data class OklabColor(val lightness: Double, val a: Double, val b: Double) {
    val chroma: Double get() = hypot(a, b)
    val hue: Double get() = atan2(b, a)

    fun toRgb(lightness: Double = this.lightness, chroma: Double = this.chroma): Int =
        NativeCabinet.receipt(23, 4) { double(a); double(b); double(lightness); double(chroma) }.getInt()

    companion object {
        fun fromRgb(rgb: Int): OklabColor {
            val reply = NativeCabinet.receipt(22, 24) { int(rgb) }
            return OklabColor(reply.getDouble(), reply.getDouble(), reply.getDouble())
        }
    }
}
