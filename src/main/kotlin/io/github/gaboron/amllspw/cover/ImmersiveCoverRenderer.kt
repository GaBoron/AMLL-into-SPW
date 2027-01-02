package io.github.gaboron.amllspw.cover

import androidx.compose.ui.geometry.Rect as PageRect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader

internal data class ImmersiveCoverFit(val width: Float, val height: Float, val sourceHeight: Float, val fullWidth: Float)

/** Resting layouts, palette samples and cached plates must agree on the same background. */
internal fun compactBackdropWeight(coverWidth: Float, width: Float, height: Float): Float {
    val fraction = coverWidth / minOf(width, height).coerceAtLeast(1f)
    val compact = ((.36f - fraction) / .18f).coerceIn(0f, 1f)
    return compact * compact * (3f - 2f * compact)
}

/** Geometry shared by the live shader and the cached video's redraw region. */
internal fun immersiveCoverFit(anchor: Rect, viewportWidth: Float, crop: Rect): ImmersiveCoverFit {
    // Reduce side blending continuously over the last 8% of the inset on either side.
    val inset = maxOf(anchor.left, viewportWidth - anchor.right)
    val fullWidth = (1f - inset / (viewportWidth * .08f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    val side = anchor.width.coerceAtLeast(1f)
    val longest = maxOf(crop.width, crop.height)
    val fit = crop.width / longest
    val width = side * (fit + (1f - fit) * fullWidth)
    val height = minOf(side * crop.height / longest, anchor.height.coerceAtLeast(1f))
    // Scale tall images uniformly to reach the sides and sample the middle of the source.
    val sourceHeight = (height / width * crop.width / crop.height).coerceAtMost(1f)
    return ImmersiveCoverFit(width, height, sourceHeight, fullWidth)
}

/** Draws the cover and its extension in one coordinate system as the layout moves or resizes. */
internal class ImmersiveCoverRenderer(effect: RuntimeEffect, private val cover: ImmersiveCover) : AutoCloseable {
    private data class Frame(val anchor: Rect, val tone: ImmersiveBackdropTone?, val textRegions: List<PageRect>?,
        val width: Float, val height: Float, val regionBlend: ImmersiveToneMask?, val compactWeight: Float)

    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()
    private var frame: Frame? = null
    private var shader: Shader? = null
    private var videoFrame: ImageBitmap = cover.original

    init {
        installTexture("original", cover.original)
        installTexture("movingArt", cover.original)
        builder.uniform("movingScale", 1f, 1f)
        builder.uniform("motionCover", if (cover.moving) 1f else 0f)
        installTexture("surround", cover.surround)
        installTexture("detailMask", cover.detailMask)
        installTexture("ambient", cover.ambient)
        installTexture("adaptiveEdges", cover.adaptiveEdges ?: cover.detailMask)
        installTexture("material", cover.material)
        builder.uniform("hasAdaptiveEdges", if (cover.adaptiveEdges == null) 0f else 1f)
        val crop = cover.crop
        builder.uniform("crop", crop.left, crop.top, crop.width, crop.height)
        builder.uniform("profile", cover.profile.groundWeight, cover.profile.textureGain, cover.profile.perimeterContrast)
        fun color(name: String, rgb: Int) {
            builder.uniform(name, component(rgb, 16) / 255f, component(rgb, 8) / 255f, component(rgb, 0) / 255f)
        }
        color("ground", cover.profile.ground)
        val corners = cover.compactCorners
        color("upperLeft", corners.topLeft)
        color("upperRight", corners.topRight)
        color("lowerLeft", corners.bottomLeft)
        color("lowerRight", corners.bottomRight)
    }

    private fun installTexture(name: String, bitmap: ImageBitmap) {
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
            image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR).use { shader ->
                builder.child(name, shader)
            }
        }
    }

    fun draw(canvas: Canvas, width: Float, height: Float, anchor: Rect, tone: ImmersiveBackdropTone? = null,
        opacity: Float = 1f, textRegions: List<PageRect>? = null, regionBlend: ImmersiveToneMask? = null,
        video: ImageBitmap? = null, drawBounds: Rect = Rect.makeWH(width, height), compactWeight: Float? = null) {
        val next = Frame(anchor, tone, textRegions, width, height, regionBlend,
            compactWeight ?: compactBackdropWeight(anchor.width, width, height))
        val image = video?.takeIf { cover.moving }
            ?: cover.original
        if (frame != next || videoFrame !== image) {
            if (videoFrame !== image) {
                installTexture("movingArt", image)
                builder.uniform("movingScale", image.width.toFloat() / cover.original.width,
                    image.height.toFloat() / cover.original.height)
                videoFrame = image
            }
            val replacement = makeShader(next)
            paint.shader = replacement
            shader?.close()
            shader = replacement
            frame = next
        }
        paint.setAlphaf(opacity)
        canvas.drawRect(drawBounds, paint)
    }

    private fun makeShader(frame: Frame): Shader {
        val (anchor, tone, textRegions, width, height, regionBlend) = frame
        val fit = immersiveCoverFit(anchor, width, cover.crop)
        builder.uniform("anchor", (anchor.left + anchor.right) / 2f, (anchor.top + anchor.bottom) / 2f,
            fit.width, fit.height)
        val roughness = ((cover.profile.textureGain - 0.42f) / (0.90f - 0.42f)).coerceIn(0f, 1f)
            .let { it * it * (3f - 2f * it) }
        val farTexture = 0.20f + (0.78f - 0.20f) * roughness
        val cellSize = (maxOf(fit.width, fit.height) * (MATERIAL_SWATCH.toFloat() / (2f * COVER_SAMPLE_SIZE)))
            .coerceIn(2.5f, 4.5f + (7.0f - 4.5f) * roughness)
        builder.uniform("detailMetrics", farTexture, 1f / cellSize)
        builder.uniform("fullWidth", fit.fullWidth)
        builder.uniform("sourceHeight", fit.sourceHeight)
        builder.uniform("compactPage", 1f / width.coerceAtLeast(1f), 1f / height.coerceAtLeast(1f), frame.compactWeight)
        builder.setImmersiveTone(tone, regionBlend?.regions ?: textRegions, height,
            regionBlend?.next.orEmpty(), regionBlend?.fraction ?: 0f)
        return builder.makeShader()
    }

    override fun close() {
        paint.close()
        shader?.close()
        builder.close()
    }

    companion object {
        fun makeEffect(): RuntimeEffect = RuntimeEffect.makeForShader("""
            uniform shader original;
            uniform shader movingArt;
            uniform float2 movingScale;
            uniform shader surround;
            uniform shader detailMask;
            uniform shader ambient;
            uniform shader adaptiveEdges;
            uniform shader material;
            uniform float4 crop;
            uniform float4 anchor;
            uniform float2 detailMetrics;
            uniform float sourceHeight;
            uniform float fullWidth;
            uniform float3 profile;
            uniform float3 ground;
            uniform float3 compactPage;
            uniform float3 upperLeft;
            uniform float3 upperRight;
            uniform float3 lowerLeft;
            uniform float3 lowerRight;
            uniform float hasAdaptiveEdges;
            uniform float motionCover;

            float3 cellRandom(float2 cell) {
                float3 h = fract(float3(cell.x, cell.y, cell.x) * float3(0.1031, 0.1030, 0.0973));
                h += dot(h, h.yzx + 33.33);
                return fract((h.xxy + h.yzz) * h.zyx);
            }

            half3 swatch(float2 cell, float2 grid, float sector) {
                const float columns = ${MATERIAL_COLUMNS}.0;
                const float tile = ${MATERIAL_TILE}.0;
                const float swatchSize = ${MATERIAL_SWATCH}.0;
                float3 random = cellRandom(cell + 19.0);
                float column = floor(random.z * columns);
                float row = floor(random.x * ${MATERIAL_ROWS}.0);
                float2 patchOrigin = float2(column, row) * tile;
                float2 uv = clamp((grid - cell) * 0.5 + 0.5, 0.0, 1.0);
                float2 offset = random.yz * (tile - swatchSize - 1.0);
                if (fract(random.x * 31.0) > 0.5) uv.x = 1.0 - uv.x;
                if (fract(random.y * 31.0) > 0.5) uv.y = 1.0 - uv.y;
                float2 point = 0.5 + offset + uv * swatchSize;
                if (sector < 0.0) return material.eval(patchOrigin + point).rgb - half3(128.0 / 255.0);
                float first = floor(sector);
                float next = mod(first + 1.0, columns);
                half3 a = material.eval(float2(first * tile, patchOrigin.y) + point).rgb;
                half3 b = material.eval(float2(next * tile, patchOrigin.y) + point).rgb;
                return mix(a, b, smoothstep(0.0, 1.0, fract(sector))) - half3(128.0 / 255.0);
            }

            half3 broadColor(float2 p) {
                // Use one radial mapping for both axes. Independent axis clamps or
                // edge projections leave horizontal and vertical color bands.
                float radius = length(p);
                float extra = max(radius - 0.68, 0.0);
                float projected = min(radius, 0.68) + 0.79 * extra / (0.79 + extra);
                float2 uv = p * (projected / max(radius, 0.0001));
                half3 field = surround.eval((uv / 3.0 + 0.5) * ${COVER_SURROUND_SIZE}.0).rgb;
                float3 difference = abs(float3(field) - ground);
                float deviation = max(difference.r, max(difference.g, difference.b));
                float suppression = profile.x * (1.0 - smoothstep(0.035, 0.13, deviation));
                return mix(field, half3(ground), suppression);
            }

            half3 backdrop(float2 pixel, float2 p) {
                // Only the immediate seam follows the small sleeve. Further out,
                // page coordinates prevent any edge from projecting a long wedge.
                float blend = compactPage.z * smoothstep(0.36, 1.12, length(p));
                if (blend <= 0.0) return broadColor(p);
                float2 uv = pixel * compactPage.xy;
                float across = smoothstep(-0.1, 1.1, uv.x);
                float3 upper = mix(upperLeft, upperRight, across);
                float3 lower = mix(lowerLeft, lowerRight, across);
                // Let the lower edge colors fill the lyric area below the header.
                float up = 1.0 - uv.y;
                half3 field = half3(mix(lower, upper, up * up * up));
                if (blend >= 1.0) return field;
                return mix(broadColor(p), field, blend);
            }

            half3 sampleAmbient(float2 p, float distance) {
                const float plate = ${COVER_AMBIENT_PLATE}.0;
                const float last = float(${COVER_AMBIENT_LEVELS} - 1);
                // The padded plane is sampled at the actual screen position, including beyond corners.
                float2 uv = p * ${COVER_AMBIENT_SOURCE}.0 + plate * 0.5;
                float uniformLevel = smoothstep(0.0, 0.18, distance) + smoothstep(0.07, 0.40, distance)
                    + smoothstep(0.23, 0.70, distance);
                float regionalLevel = smoothstep(0.0, 0.27, distance) + smoothstep(0.15, 0.47, distance)
                    + smoothstep(0.26, 0.74, distance);
                float level = mix(regionalLevel, uniformLevel, profile.x);
                level = min(last, level + profile.z * 0.35 * smoothstep(0.015, 0.16, distance));
                float first = floor(level);
                float second = min(last, first + 1.0);
                half3 a = ambient.eval(uv + float2(0.0, first * plate)).rgb;
                half3 b = ambient.eval(uv + float2(0.0, second * plate)).rgb;
                return mix(a, b, fract(level));
            }

            float2 edgeGrain(float2 p, float distance) {
                const float side = ${COVER_SAMPLE_SIZE}.0;
                if (hasAdaptiveEdges < 0.5 || distance <= 0.0 || distance >= 0.64) return float2(0.0);

                bool vertical = abs(p.x) > abs(p.y);
                float along = (vertical ? p.y : p.x) + 0.5;
                float corner = smoothstep(0.0, 0.12, min(along, 1.0 - along));
                float support = corner * smoothstep(0.0, 0.05, distance) *
                    (1.0 - smoothstep(0.18, 0.64, distance));
                if (support <= 0.0) return float2(0.0);
                float edge = vertical ? (p.x < 0.0 ? 0.0 : 1.0) : (p.y < 0.0 ? 2.0 : 3.0);
                float2 row = float2(clamp(along * side, 0.5, side - 0.5), edge + 0.5);
                float2 materialInfo = adaptiveEdges.eval(row).rg;
                return float2(materialInfo.x, materialInfo.y * support);
            }

            half3 surfaceDetail(float2 pixel, float sector) {
                // Each tile spans two cells. Overlap neighbors at a fixed aspect to hide the grid.
                float2 grid = pixel * detailMetrics.y;
                float2 cell = floor(grid);
                float2 weight = smoothstep(float2(0.0), float2(1.0), fract(grid));
                half3 upper = mix(swatch(cell, grid, sector),
                    swatch(cell + float2(1, 0), grid, sector), weight.x);
                half3 lower = mix(swatch(cell + float2(0, 1), grid, sector),
                    swatch(cell + float2(1, 1), grid, sector), weight.x);
                return mix(upper, lower, weight.y);
            }

            $immersiveToneShader

            half4 main(float2 pixel) {
                float2 p = (pixel - anchor.xy) / anchor.zw;
                float radius = max(abs(p.x), abs(p.y));
                float2 uv = float2(p.x, p.y * sourceHeight) + 0.5;
                half2 matte = half2(1.0, 1.0);
                if (radius < 0.76) {
                    matte = detailMask.eval(clamp(uv, 0.0, 1.0) * ${COVER_SAMPLE_SIZE}.0).rg;
                }
                half weight = 0.0;
                half3 coverColor = half3(0.0);
                if (radius < 0.5) {
                    float featherY = smoothstep(0.0, 0.13, 0.5 - abs(p.y));
                    float featherX = smoothstep(0.0, max(0.00001, 0.13 * (1.0 - fullWidth)), 0.5 - abs(p.x));
                    weight = mix(matte.r, 1.0, max(motionCover, fullWidth)) * featherX * featherY;
                    float2 source = crop.xy + uv * crop.zw;
                    half4 cover = original.eval(source);
                    if (motionCover > 0.0) {
                        // Keep the first frame at the seam while motion plays in the center.
                        float seam = max(abs(p.y), abs(p.x) * (1.0 - fullWidth));
                        cover = mix(cover, movingArt.eval(source * movingScale), 1.0 - smoothstep(0.37, 0.49, seam));
                    }
                    coverColor = cover.rgb + half3(9.0 / 255.0) * (1.0 - cover.a);
                    if (weight >= 1.0) return half4(coverColor, 1.0);
                }
                // Smooth scenes use only a trace. Actual grain can stay visible across the page.
                float textureEnvelope = mix(1.0, detailMetrics.x, smoothstep(0.52, 1.30, radius));
                if (radius < 0.76) {
                    float joinTexture = mix(0.22, 1.0, matte.g);
                    textureEnvelope *= mix(joinTexture, 1.0, smoothstep(0.50, 0.76, radius));
                }
                float distance = length(max(abs(p) - 0.5, 0.0));
                half3 background = backdrop(pixel, p);
                float2 localGrain = float2(0.0);
                if (radius > 0.34 && distance < 0.74) {
                    float seam = smoothstep(0.34, 0.47, radius);
                    half3 continuation = sampleAmbient(p, distance);
                    localGrain = edgeGrain(p, distance);
                    float falloff = smoothstep(0.04, mix(0.59, 0.41, profile.x), distance);
                    // Keep the original adjacent colors at the join. Fade strong local
                    // deviations faster once the broad perimeter colors take over.
                    float3 delta = abs(float3(continuation) - float3(background));
                    float difference = max(delta.r, max(delta.g, delta.b));
                    float halo = smoothstep(0.10, 0.38, difference) * smoothstep(0.03, 0.23, distance);
                    float strength = (1.0 - falloff) * (1.0 - 0.56 * halo) * mix(0.91, 0.60, profile.x);
                    background = mix(background, continuation, strength * seam);
                }
                half3 detail = profile.y > 0.0 ? surfaceDetail(pixel, -1.0) * (profile.y * textureEnvelope) : half3(0.0);
                if (localGrain.y > 0.0) {
                    float sector = mod(atan(p.y, p.x) * (4.0 / 3.14159265) + 8.0, 8.0);
                    float regionalGain = mix(profile.y * 0.26, max(0.53, profile.y * 1.25), localGrain.x);
                    half3 nearby = surfaceDetail(pixel, sector) * (regionalGain * textureEnvelope);
                    detail = mix(detail, nearby, localGrain.y * 0.75);
                }
                background = clamp(background + detail, 0.0, 1.0);
                background = supportInk(pixel, background);
                if (weight <= 0.0) return half4(background, 1.0);
                // Blending in linear light avoids a dark fringe on light artwork.
                half3 mixed = half3(encodeSrgb(mix(decodeSrgb(background), decodeSrgb(coverColor), weight)));
                return half4(mixed, 1.0);
            }
        """.trimIndent())
    }
}
