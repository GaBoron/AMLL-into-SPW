package io.github.gaboron.amllspw.cover

import androidx.compose.ui.geometry.Rect
import org.jetbrains.skia.RuntimeShaderBuilder

private const val SHADOW_COLOR_FLOOR = .025

internal data class ImmersiveInk(
    val primary: Int,
    val secondary: Int,
    val rail: Int,
    val spectrumRail: Int,
    val bubble: Int,
    val bubbleText: Int,
)

internal data class ImmersiveBackdropTone(val darken: Boolean, val knee: Double, val compression: Double) {
    fun luminance(level: Double) = NativeCover.toneLevel(darken, knee, compression, level)
    fun color(rgb: Int) = NativeCover.toneColor(darken, knee, compression, rgb)
}

internal data class ImmersiveToneMask(val regions: List<Rect>, val next: List<Rect> = emptyList(), val fraction: Float = 0f)

private val INK_REGION_UNIFORMS = arrayOf("inkRegion0", "inkRegion1", "inkRegion2")
private val NEXT_INK_REGION_UNIFORMS = arrayOf("nextInkRegion0", "nextInkRegion1", "nextInkRegion2")

internal fun RuntimeShaderBuilder.setImmersiveTone(tone: ImmersiveBackdropTone?, regions: List<Rect>?, height: Float,
    next: List<Rect> = emptyList(), fraction: Float = 0f) {
    uniform("inkTone", if (tone?.darken == true) 1f else 0f, tone?.knee?.toFloat() ?: 0f,
        tone?.compression?.toFloat() ?: 0f)
    uniform("inkFeather", if (regions == null) 0f else maxOf(16f, height * .32f))
    uniform("inkRegionBlend", fraction)
    for (index in 0..2) {
        val region = regions?.getOrNull(index)
        uniform(INK_REGION_UNIFORMS[index], region?.left ?: 0f, region?.top ?: 0f, region?.right ?: -1f, region?.bottom ?: -1f)
    }
    for (index in 0..2) {
        val region = next.getOrNull(index)
        uniform(NEXT_INK_REGION_UNIFORMS[index], region?.left ?: 0f, region?.top ?: 0f, region?.right ?: -1f, region?.bottom ?: -1f)
    }
}

/** The cover and its mix reveal run the same tone transform in linear sRGB. */
internal val immersiveToneShader = """
    uniform float3 inkTone;
    uniform float inkFeather;
    uniform float4 inkRegion0;
    uniform float4 inkRegion1;
    uniform float4 inkRegion2;
    uniform float4 nextInkRegion0;
    uniform float4 nextInkRegion1;
    uniform float4 nextInkRegion2;
    uniform float inkRegionBlend;

    float regionCoverage(float2 pixel, float4 region) {
        if (region.z < region.x || region.w < region.y) return 0.0;
        float2 outside = max(max(region.xy - pixel, pixel - region.zw), 0.0);
        return 1.0 - smoothstep(0.0, inkFeather, length(outside));
    }

    float3 decodeSrgb(float3 color) {
        return mix(color / 12.92, pow((color + 0.055) / 1.055, float3(2.4)), step(0.04045, color));
    }

    float3 encodeSrgb(float3 color) {
        return mix(color * 12.92, 1.055 * pow(color, float3(1.0 / 2.4)) - 0.055, step(0.0031308, color));
    }

    float3 adjustBackdrop(float3 color, float3 tone) {
        bool darken = tone.x > 0.5;
        float luminance = dot(color, float3(0.2126, 0.7152, 0.0722));
        float value = darken ? luminance : 1.0 - luminance;
        float above = value - tone.y;
        if (above <= 0.0) return color;
        float mappedValue = tone.y + above / (1.0 + tone.z * above);
        float mapped = darken ? mappedValue : 1.0 - mappedValue;
        // Lift luminance with a hue-preserving gain in the shadows. Limit it only
        // where a channel would run out of gamut, or the source is almost black.
        float peak = max(color.r, max(color.g, color.b));
        float scale = darken ? mapped / max(luminance, 0.00001) :
            min((mapped + $SHADOW_COLOR_FLOOR) / (luminance + $SHADOW_COLOR_FLOOR),
                (1.0 - mapped) / max(peak - luminance, 0.00001));
        return clamp(mapped + (color - luminance) * scale, 0.0, 1.0);
    }

    half3 supportInk(float2 pixel, half3 color) {
        if (inkTone.z <= 0.0) return color;
        float coverage = inkFeather <= 0.0 ? 1.0 : max(regionCoverage(pixel, inkRegion0),
            max(regionCoverage(pixel, inkRegion1), regionCoverage(pixel, inkRegion2)));
        if (inkRegionBlend > 0.0 && inkFeather > 0.0) {
            float next = max(regionCoverage(pixel, nextInkRegion0),
                max(regionCoverage(pixel, nextInkRegion1), regionCoverage(pixel, nextInkRegion2)));
            coverage = mix(coverage, next, inkRegionBlend);
        }
        if (coverage <= 0.0) return color;
        float3 linear = decodeSrgb(color);
        return half3(encodeSrgb(mix(linear, adjustBackdrop(linear, inkTone), coverage)));
    }
""".trimIndent()

internal data class ImmersivePagePalette(val ink: ImmersiveInk, val backdropTone: ImmersiveBackdropTone?)

internal fun immersivePagePalette(regions: List<IntArray>, families: List<OklabColor> = emptyList(),
    adjustBackdrop: Boolean = true, railBackdrop: IntArray? = null, toneGuide: IntArray? = null): ImmersivePagePalette {
    val hues = DoubleArray(families.size * 3)
    families.forEachIndexed { i, hue ->
        hues[3 * i] = hue.lightness
        hues[3 * i + 1] = hue.a
        hues[3 * i + 2] = hue.b
    }
    val data = NativeCover.inkPalette(regions.toTypedArray(), hues, adjustBackdrop,
        railBackdrop ?: IntArray(0), toneGuide ?: IntArray(0))
    val ink = ImmersiveInk(data[0].toInt(), data[1].toInt(), data[2].toInt(),
        data[3].toInt(), data[4].toInt(), data[5].toInt())
    val tone = if (data.size == 9) ImmersiveBackdropTone(data[6] != 0.0, data[7], data[8]) else null
    return ImmersivePagePalette(ink, tone)
}

internal fun immersiveInkFamilies(coverAccent: Int, background: IntArray): List<OklabColor> {
    val data = NativeCover.inkHues(coverAccent, background)
    return List(data.size / 3) { i -> OklabColor(data[i * 3], data[i * 3 + 1], data[i * 3 + 2]) }
}

internal fun blendImmersiveColors(samples: List<IntArray>, weights: List<Float>): IntArray =
    if (samples.size == 1) samples.single() else NativeCover.blend(samples.toTypedArray(), weights.toFloatArray())

internal fun inkLuminance(color: Int): Double = NativeCover.inkLevel(color)
internal fun inkContrast(a: Double, b: Double): Double = NativeCover.inkContrast(a, b)
