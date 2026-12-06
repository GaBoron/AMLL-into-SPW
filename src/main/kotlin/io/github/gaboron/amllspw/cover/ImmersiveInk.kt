package io.github.gaboron.amllspw.cover

import androidx.compose.ui.geometry.Rect
import org.jetbrains.skia.RuntimeShaderBuilder
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private const val BLACK = 0xff000000.toInt()
private const val WHITE = -1
private const val READABLE = 4.5
private const val READABLE_WITH_MARGIN = 4.55
private const val COMFORTABLE = 5.5
private const val DISTINCT_CHROMA = .024
private const val SOFT_CHROMA = .012
private const val SHADOW_COLOR_FLOOR = .025
private val linearSrgb = DoubleArray(256) { channel ->
    val value = channel / 255.0
    if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
}

internal data class ImmersiveInk(
    val primary: Int,
    val secondary: Int,
    val rail: Int,
    val spectrumRail: Int,
    val bubble: Int,
    val bubbleText: Int,
)

internal data class ImmersiveBackdropTone(val darken: Boolean, val knee: Double, val compression: Double) {
    fun luminance(level: Double): Double {
        val value = if (darken) level else 1 - level
        val above = (value - knee).coerceAtLeast(0.0)
        val mapped = value - above + above / (1 + compression * above)
        return if (darken) mapped else 1 - mapped
    }

    fun color(rgb: Int): Int {
        val source = inkLuminance(rgb)
        val mapped = luminance(source)
        if (abs(mapped - source) < 1e-8) return rgb
        val peak = linearSrgb[maxOf(component(rgb, 16), component(rgb, 8), component(rgb, 0))]
        val scale = if (darken) mapped / source else minOf(
            (mapped + SHADOW_COLOR_FLOOR) / (source + SHADOW_COLOR_FLOOR),
            (1 - mapped) / (peak - source).coerceAtLeast(.00001),
        )
        fun channel(shift: Int): Int {
            val level = linearSrgb[component(rgb, shift)]
            val adjusted = (mapped + (level - source) * scale).coerceIn(0.0, 1.0)
            val encoded = if (adjusted <= .0031308) adjusted * 12.92 else 1.055 * adjusted.pow(1 / 2.4) - .055
            return (encoded * 255).roundToInt().coerceIn(0, 255) shl shift
        }
        return BLACK or channel(16) or channel(8) or channel(0)
    }
}

internal data class ImmersiveToneMask(val regions: List<Rect>, val next: List<Rect> = emptyList(), val fraction: Float = 0f)

internal fun RuntimeShaderBuilder.setImmersiveTone(tone: ImmersiveBackdropTone?, regions: List<Rect>?, height: Float,
    next: List<Rect> = emptyList(), fraction: Float = 0f) {
    uniform("inkTone", if (tone?.darken == true) 1f else 0f, tone?.knee?.toFloat() ?: 0f,
        tone?.compression?.toFloat() ?: 0f)
    uniform("inkFeather", if (regions == null) 0f else maxOf(16f, height * .32f))
    uniform("inkRegionBlend", fraction)
    fun installRegions(prefix: String, bounds: List<Rect>?) {
        for (index in 0..2) {
            val region = bounds?.getOrNull(index)
            uniform("$prefix$index", region?.left ?: 0f, region?.top ?: 0f, region?.right ?: -1f, region?.bottom ?: -1f)
        }
    }
    installRegions("inkRegion", regions)
    installRegions("nextInkRegion", next)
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

private data class InkBackdropRange(val darkest: Double, val lightest: Double) {
    val prefersDark: Boolean get() = inkContrast(0.0, darkest) >= inkContrast(1.0, lightest)

    fun contrast(ink: Int): Double {
        val level = inkLuminance(ink)
        return when {
            level <= darkest -> inkContrast(level, darkest)
            level >= lightest -> inkContrast(level, lightest)
            else -> 1.0
        }
    }

    fun accent(families: List<OklabColor>, dark: Boolean, ratio: Double, minimumChroma: Double): Int? {
        if (contrast(if (dark) BLACK else WHITE) < ratio) return null
        for (family in families) {
            // Give a hue room to move in both lightness and chroma within the sRGB gamut.
            val chromas = listOf(family.chroma, family.chroma * .65, maxOf(minimumChroma, family.chroma * .35))
            for (step in 0..36) {
                val lightness = if (dark) .42 - step * .012 else .82 + step * .005
                for (chroma in chromas) {
                    val color = family.toRgb(lightness, chroma)
                    if (contrast(color) >= ratio && OklabColor.fromRgb(color).chroma >= minimumChroma) return color
                }
            }
        }
        return null
    }

    fun foreground(families: List<OklabColor>): Int {
        val dark = prefersDark
        for (family in families) {
            val hue = listOf(family)
            accent(hue, dark, COMFORTABLE, DISTINCT_CHROMA)?.let { return it }
            accent(hue, !dark, COMFORTABLE, DISTINCT_CHROMA)?.let { return it }
            accent(hue, dark, READABLE_WITH_MARGIN, DISTINCT_CHROMA)?.let { return it }
            accent(hue, !dark, READABLE_WITH_MARGIN, DISTINCT_CHROMA)?.let { return it }
        }
        if (families.isNotEmpty()) {
            accent(families, dark, READABLE, DISTINCT_CHROMA)?.let { return it }
            accent(families, !dark, READABLE, DISTINCT_CHROMA)?.let { return it }
            accent(families, dark, READABLE, SOFT_CHROMA)?.let { return it }
            accent(families, !dark, READABLE, SOFT_CHROMA)?.let { return it }
        }
        return if (dark) BLACK else WHITE
    }
}

/** Keep one ink across all visible regions, even when the artwork spans both polarities. */
internal fun immersivePagePalette(regions: List<IntArray>, families: List<OklabColor> = emptyList(),
    adjustBackdrop: Boolean = true, railBackdrop: IntArray? = null, toneGuide: IntArray? = null): ImmersivePagePalette {
    val regionalLevels = regions.map { colors -> DoubleArray(colors.size) { inkLuminance(colors[it]) }.apply { sort() } }
    // Trim isolated texture peaks per region so a small player component still counts.
    val darkest = regionalLevels.minOf { it[(it.lastIndex * .025).toInt()] }
    val lightest = regionalLevels.maxOf { it[it.lastIndex - (it.lastIndex * .025).toInt()] }
    val rawRange = InkBackdropRange(darkest, lightest)
    val neutral = rawRange.foreground(emptyList())
    val tone = if (adjustBackdrop && rawRange.contrast(neutral) < READABLE) {
        val safeRatio = 4.58
        fun correction(darken: Boolean): ImmersiveBackdropTone {
            val neutralBoundary = if (darken) 1.05 / safeRatio - .05 else safeRatio * .05 - .05
            // When correction is already necessary, reserve a narrow luminance margin for color.
            val ink = if (families.isEmpty()) null else {
                val headroom = if (darken) neutralBoundary - .018 else neutralBoundary + .024
                InkBackdropRange(headroom, headroom).accent(families, !darken, safeRatio, DISTINCT_CHROMA)
            }
            val boundary = ink?.let {
                val level = inkLuminance(it)
                if (darken) (level + .05) / safeRatio - .05 else (level + .05) * safeRatio - .05
            } ?: neutralBoundary
            val limit = if (darken) boundary else 1 - boundary
            val knee = limit - .045
            val peak = if (darken) lightest else 1 - darkest
            val compression = if (peak > limit) 1 / (limit - knee) - 1 / (peak - knee) else 0.0
            return ImmersiveBackdropTone(darken, knee, compression)
        }
        fun cost(candidate: ImmersiveBackdropTone): Double {
            fun change(level: Double) = abs(cbrt(candidate.luminance(level)) - cbrt(level))
            val readingCost = regionalLevels.sumOf { levels -> levels.sumOf(::change) / levels.size } / regionalLevels.size
            // Favor the polarity that would also disturb the cover's surrounding colors least.
            val surroundCost = toneGuide?.takeIf { it.isNotEmpty() }?.map { change(inkLuminance(it)) }?.average() ?: 0.0
            return readingCost + surroundCost * .85
        }
        val shade = correction(true)
        val lift = correction(false)
        if (cost(shade) <= cost(lift)) shade else lift
    } else null
    val range = if (tone == null) rawRange else InkBackdropRange(tone.luminance(darkest), tone.luminance(lightest))
    val primary = range.foreground(families)
    val dark = inkLuminance(primary) < .5
    val pageColors = regions.reduce { combined, region -> combined + region }
    val rawAverage = averageInkColor(pageColors)
    val average = tone?.color(rawAverage) ?: rawAverage
    val secondary = (7 downTo 1).asSequence().map { mixInk(primary, average, it * .04) }
        .firstOrNull { range.contrast(it) >= READABLE } ?: primary
    val family = OklabColor.fromRgb(primary).takeIf { it.chroma >= SOFT_CHROMA } ?: families.firstOrNull()
    val bubble = if (dark) {
        family?.toRgb(.24, minOf(family.chroma, .045)) ?: 0xff252525.toInt()
    } else {
        family?.toRgb(.94, minOf(family.chroma, .045)) ?: 0xffededed.toInt()
    }
    val bubbleText = if (inkContrast(inkLuminance(BLACK), inkLuminance(bubble)) >=
        inkContrast(inkLuminance(WHITE), inkLuminance(bubble))) BLACK else WHITE
    val railColors = railBackdrop?.takeIf { it.isNotEmpty() } ?: pageColors
    val (rail, spectrumRail) = controlRailColors(primary, railColors, tone)
    return ImmersivePagePalette(ImmersiveInk(primary, secondary, rail, spectrumRail, bubble, bubbleText), tone)
}

private fun controlRailColors(primary: Int, backdrop: IntArray, tone: ImmersiveBackdropTone?): Pair<Int, Int> {
    val level = inkLuminance(primary)
    val samples = backdrop.sortedBy(::inkLuminance)
    val darkInk = level < .5
    // Work against the nearest regular surface under the controls, with a small trim for grain.
    val trim = (samples.lastIndex * .04).toInt()
    val base = samples[if (darkInk) trim else samples.lastIndex - trim]
    val surface = tone?.color(base) ?: base
    val surfaceLevel = inkLuminance(surface)
    val candidates = (1..64).map { mixInk(surface, primary, it / 64.0) }
    fun fromFill(color: Int) = inkContrast(level, inkLuminance(color))
    fun fromSurface(color: Int) = inkContrast(surfaceLevel, inkLuminance(color))
    fun rail(surfaceMinimum: Double): Int =
        candidates.firstOrNull { fromSurface(it) >= surfaceMinimum && fromFill(it) >= 2.7 }
            ?: candidates.maxBy { minOf(fromSurface(it) / surfaceMinimum, fromFill(it) / 2.7) }
    // The small spectrum dots need a little more contrast against the page than the solid rail.
    return rail(1.45) to rail(1.65)
}

/** Favor related cover and backdrop hues, with alternatives when one hue has little contrast headroom. */
internal fun immersiveInkFamilies(coverAccent: Int, background: IntArray): List<OklabColor> {
    val accent = OklabColor.fromRgb(coverAccent)
    val surface = OklabColor.fromRgb(averageInkColor(background))
    val direction = background.map(OklabColor::fromRgb).maxBy { it.chroma }
    val blend = if (accent.a * surface.a + accent.b * surface.b > .5 * accent.chroma * surface.chroma)
        OklabColor(.5, .45 * accent.a + .55 * surface.a, .45 * accent.b + .55 * surface.b) else null
    val palette = mutableListOf<OklabColor>()
    fun addHue(hue: OklabColor) {
        if (hue.chroma < .018 || palette.any { it.a * hue.a + it.b * hue.b > .99 * it.chroma * hue.chroma }) return
        val scale = hue.chroma.coerceIn(.06, .125) / hue.chroma
        palette.add(hue.copy(a = hue.a * scale, b = hue.b * scale))
    }
    listOfNotNull(blend, accent, surface, direction).forEach(::addHue)
    val base = palette.firstOrNull() ?: OklabColor.fromRgb(0xff496b83.toInt())
    addHue(base)
    // Keep a relationship to the artwork when its own hues cannot hold readable color.
    val scale = minOf(base.chroma, .075) / base.chroma
    for (rotation in listOf(-30.0, 30.0, 150.0, -150.0)) {
        val radians = Math.toRadians(rotation)
        addHue(base.copy(a = (base.a * cos(radians) - base.b * sin(radians)) * scale,
            b = (base.a * sin(radians) + base.b * cos(radians)) * scale))
    }
    return palette
}

private fun averageInkColor(colors: IntArray): Int {
    fun channel(shift: Int) = (colors.sumOf { component(it, shift) } / colors.size) shl shift
    return BLACK or channel(16) or channel(8) or channel(0)
}

private fun mixInk(a: Int, b: Int, fraction: Double): Int {
    fun channel(shift: Int): Int {
        val from = component(a, shift)
        return (from + (component(b, shift) - from) * fraction).roundToInt() shl shift
    }
    return BLACK or channel(16) or channel(8) or channel(0)
}

/** Weighted SrcOver colors as seen by the opaque backdrop layers on the page. */
internal fun blendImmersiveColors(samples: List<IntArray>, weights: List<Float>): IntArray {
    if (samples.size == 1) return samples.single()
    return IntArray(samples.first().size) { index ->
        var red = 0f
        var green = 0f
        var blue = 0f
        for (layer in samples.indices) {
            val color = samples[layer][index]
            val weight = weights[layer]
            red += component(color, 16) * weight
            green += component(color, 8) * weight
            blue += component(color, 0) * weight
        }
        BLACK or (red.roundToInt().coerceIn(0, 255) shl 16) or
            (green.roundToInt().coerceIn(0, 255) shl 8) or blue.roundToInt().coerceIn(0, 255)
    }
}

internal fun inkLuminance(color: Int): Double =
    .2126 * linearSrgb[component(color, 16)] + .7152 * linearSrgb[component(color, 8)] +
        .0722 * linearSrgb[component(color, 0)]

internal fun inkContrast(a: Double, b: Double): Double = (maxOf(a, b) + .05) / (minOf(a, b) + .05)
