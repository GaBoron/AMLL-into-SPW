package io.github.gaboron.amllspw.cover

import io.github.gaboron.amllspw.core.NativeCore

internal object NativeCover {
    init { NativeCore.load() }

    @JvmStatic external fun newCache(): Long
    @JvmStatic external fun freeCache(id: Long)
    @JvmStatic external fun lookup(id: Long, key: String, byDigest: Boolean): Int
    @JvmStatic external fun publish(id: Long, key: String, digest: String): Int
    @JvmStatic external fun fingerprint(bytes: ByteArray): String
    @JvmStatic external fun thumbnail(bytes: ByteArray): IntArray?
    @JvmStatic external fun fetchArtwork(url: String): ByteArray?

    @JvmStatic external fun modified(path: String): Long
    @JvmStatic external fun formatVideo(path: String): String?
    @JvmStatic external fun sidecars(path: String): Array<String>
    @JvmStatic external fun startVideo(executable: String, path: String, still: Boolean, edge: Int): Long
    @JvmStatic external fun readRgba(id: Long, poster: Boolean, info: IntArray): ByteArray?
    @JvmStatic external fun installDecoder(base: String, data: ByteArray): String
    @JvmStatic external fun stopVideo(id: Long)

    @JvmStatic external fun trim(pixels: IntArray): IntArray
    @JvmStatic external fun profileData(pixels: IntArray): IntArray
    @JvmStatic external fun field(pixels: IntArray, mask: BooleanArray?): FloatArray
    @JvmStatic external fun fieldPixels(data: FloatArray): IntArray
    @JvmStatic external fun fieldColor(data: FloatArray, x: Int, y: Int): Int
    @JvmStatic external fun surround(data: FloatArray): IntArray
    @JvmStatic external fun corners(data: FloatArray, ground: Int, weight: Float): IntArray
    @JvmStatic external fun matte(pixels: IntArray, data: FloatArray, ground: Int, weight: Float, refined: Boolean): IntArray
    @JvmStatic external fun ambientAtlas(pixels: IntArray, mask: BooleanArray, field: FloatArray): IntArray
    @JvmStatic external fun edgeAtlas(pixels: IntArray, mask: BooleanArray): IntArray
    @JvmStatic external fun swatches(pixels: IntArray): IntArray

    @JvmStatic external fun oklab(color: Int): DoubleArray
    @JvmStatic external fun inkLevel(color: Int): Double
    @JvmStatic external fun inkContrast(a: Double, b: Double): Double
    @JvmStatic external fun toneLevel(dark: Boolean, knee: Double, compression: Double, level: Double): Double
    @JvmStatic external fun toneColor(dark: Boolean, knee: Double, compression: Double, color: Int): Int
    @JvmStatic external fun inkHues(accent: Int, background: IntArray): DoubleArray
    @JvmStatic external fun inkPalette(regions: Array<IntArray>, hues: DoubleArray,
        adjust: Boolean, rail: IntArray, guide: IntArray): DoubleArray
    @JvmStatic external fun blend(samples: Array<IntArray>, weights: FloatArray): IntArray
}
