package io.github.gaboron.amllspw.cover

internal data class OklabColor(val lightness: Double, val a: Double, val b: Double) {
    val chroma: Double get() = kotlin.math.hypot(a, b)

    companion object {
        fun fromRgb(rgb: Int): OklabColor = NativeCover.oklab(rgb).let { OklabColor(it[0], it[1], it[2]) }
    }
}
