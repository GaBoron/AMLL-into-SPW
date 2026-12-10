package io.github.gaboron.amllspw.lyrics

import io.github.gaboron.amllspw.nativebridge.NativeCabinet

internal object TtmlTime {
    fun parse(value: String, frameRate: Double = 30.0, tickRate: Double = 1.0): Long? =
        NativeCabinet.receipt(21, 8) { text(value); double(frameRate); double(tickRate) }
            .getLong().takeIf { it >= 0 }
}
