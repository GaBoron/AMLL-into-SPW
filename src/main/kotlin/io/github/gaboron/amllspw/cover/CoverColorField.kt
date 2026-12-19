package io.github.gaboron.amllspw.cover

import org.jetbrains.skia.Rect

// Texture sizes and channel order shared by the Rust generator and Skia shaders.
internal const val COVER_SAMPLE_SIZE = 128
internal const val COVER_PLATE_SIZE = COVER_SAMPLE_SIZE * 3
internal const val COVER_SURROUND_SIZE = 96
internal const val COVER_AMBIENT_SOURCE = COVER_SAMPLE_SIZE / 2
internal const val COVER_AMBIENT_PLATE = 160
internal const val COVER_AMBIENT_LEVELS = 4
internal const val MATERIAL_TILE = 24
internal const val MATERIAL_COLUMNS = 8
internal const val MATERIAL_ROWS = 3
internal const val MATERIAL_SWATCH = 9

internal enum class CoverSide { LEFT, RIGHT, TOP, BOTTOM }
internal data class CoverCorners(val topLeft: Int, val topRight: Int, val bottomLeft: Int, val bottomRight: Int)
internal data class CoverEdgeMatte(val mask: IntArray, val background: BooleanArray)
internal data class CoverBackdropProfile(
    val ground: Int,
    val groundWeight: Float,
    val textureGain: Float,
    val perimeterContrast: Float,
)

internal class CoverColorField(source: IntArray, edgeBackground: BooleanArray? = null) {
    val data = NativeCover.field(source, edgeBackground)

    fun pixels() = NativeCover.fieldPixels(data)
    fun color(x: Int, y: Int) = NativeCover.fieldColor(data, x, y)

    fun compactCorners(profile: CoverBackdropProfile): CoverCorners {
        val c = NativeCover.corners(data, profile.ground, profile.groundWeight)
        return CoverCorners(c[0], c[1], c[2], c[3])
    }

    fun surroundPixels(checkCancellation: () -> Unit): IntArray {
        checkCancellation()
        return NativeCover.surround(data)
    }
}

internal fun coverBackdropProfile(source: IntArray): CoverBackdropProfile {
    val profile = NativeCover.profileData(source)
    return CoverBackdropProfile(profile[0], Float.fromBits(profile[1]), Float.fromBits(profile[2]), Float.fromBits(profile[3]))
}

internal fun trimCoverMatte(crop: Rect, pixels: IntArray): Rect {
    val edges = NativeCover.trim(pixels)
    val scale = crop.width / COVER_SAMPLE_SIZE
    return Rect.makeLTRB(crop.left + edges[0] * scale, crop.top + edges[2] * scale,
        crop.right - edges[1] * scale, crop.bottom - edges[3] * scale)
}

internal fun coverDetailMask(source: IntArray, field: CoverColorField, profile: CoverBackdropProfile): IntArray =
    NativeCover.matte(source, field.data, profile.ground, profile.groundWeight, false)

internal fun coverEdgeMatte(source: IntArray, field: CoverColorField, profile: CoverBackdropProfile): CoverEdgeMatte {
    val planes = NativeCover.matte(source, field.data, profile.ground, profile.groundWeight, true)
    return CoverEdgeMatte(planes.copyOf(source.size), BooleanArray(source.size) { planes[it + source.size] != 0 })
}

internal fun adaptiveCoverEdges(source: IntArray, background: BooleanArray, checkCancellation: () -> Unit): IntArray {
    checkCancellation()
    return NativeCover.edgeAtlas(source, background)
}

internal fun coverAmbientAtlas(source: IntArray, background: BooleanArray, field: CoverColorField,
    checkCancellation: () -> Unit): IntArray {
    checkCancellation()
    return NativeCover.ambientAtlas(source, background, field.data)
}

internal fun extractCoverMaterial(source: IntArray): IntArray = NativeCover.swatches(source)
internal fun component(color: Int, shift: Int): Int = (color ushr shift) and 255
