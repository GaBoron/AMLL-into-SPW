package io.github.gaboron.amllspw.cover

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

/** Draws the cover and its extension in one coordinate system as the layout moves or resizes. */
internal class ImmersiveCoverRenderer(effect: RuntimeEffect, cover: ImmersiveCover) : AutoCloseable {
    private data class Frame(val anchor: Rect,
        val tone: ImmersiveBackdropTone?)

    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()
    private var frame: Frame? = null
    private var shader: Shader? = null

    init {
        installTexture("original", cover.original)
        installTexture("colorField", cover.colorField)
        installTexture("detailMask", cover.detailMask)
        installTexture("ambient", cover.ambient)
        installTexture("adaptiveEdges", cover.adaptiveEdges ?: cover.detailMask)
        installTexture("material", cover.material)
        builder.uniform("hasAdaptiveEdges", if (cover.adaptiveEdges == null) 0f else 1f)
        builder.uniform("originalSize", cover.original.width.toFloat(), cover.original.height.toFloat())
        val crop = cover.crop
        builder.uniform("crop", crop.left, crop.top, crop.width, crop.height)
        builder.uniform("profile", cover.profile.groundWeight, cover.profile.textureGain, cover.profile.perimeterContrast)
        val ground = cover.profile.ground
        builder.uniform("ground", component(ground, 16) / 255f, component(ground, 8) / 255f, component(ground, 0) / 255f)
    }

    private fun installTexture(name: String, bitmap: ImageBitmap) {
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
            image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR).use { shader ->
                builder.child(name, shader)
            }
        }
    }

    fun draw(canvas: Canvas, width: Float, height: Float, anchor: Rect, tone: ImmersiveBackdropTone? = null,
        opacity: Float = 1f) {
        val next = Frame(anchor, tone)
        if (frame != next) {
            val replacement = makeShader(next)
            paint.shader = replacement
            shader?.close()
            shader = replacement
            frame = next
        }
        paint.setAlphaf(opacity)
        canvas.drawRect(Rect.makeWH(width, height), paint)
    }

    private fun makeShader(frame: Frame): Shader {
        val (anchor, tone) = frame
        // A narrow viewport can collapse the layout slot. Keep the background defined in that case.
        builder.uniform("anchor", (anchor.left + anchor.right) / 2f, (anchor.top + anchor.bottom) / 2f,
            anchor.width.coerceAtLeast(1f))
        builder.uniform("backdropTone", if (tone?.darken == true) 1f else 0f,
            tone?.knee?.toFloat() ?: 0f, tone?.compression?.toFloat() ?: 0f)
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
            uniform shader colorField;
            uniform shader detailMask;
            uniform shader ambient;
            uniform shader adaptiveEdges;
            uniform shader material;
            uniform float4 crop;
            uniform float2 originalSize;
            uniform float3 anchor;
            uniform float3 profile;
            uniform float3 ground;
            uniform float3 backdropTone;
            uniform float hasAdaptiveEdges;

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

            half3 fieldColor(float2 p) {
                return colorField.eval((p / 3.0 + 0.5) * ${COVER_FIELD_SIZE}.0).rgb;
            }

            float colorDifference(half3 a, half3 b) {
                float3 channels = abs(float3(a) - float3(b));
                return max(channels.r, max(channels.g, channels.b));
            }

            half3 broadColor(float2 p) {
                // Carry each part of the perimeter into its own space. Compress distance
                // only after the near field, so the same colors reach the viewport edges.
                float2 extra = max(abs(p) - 0.59, 0.0);
                float2 projected = sign(p) * (min(abs(p), 0.59) + 0.28 * extra / (0.28 + extra));
                half3 field = fieldColor(projected);
                float normal = max(abs(p.x), abs(p.y));
                float dominance = abs(abs(p.x) - abs(p.y));
                float extension = smoothstep(0.55, 0.82, normal) * smoothstep(0.03, 0.24, dominance);
                if (extension > 0.0) {
                    bool side = abs(p.x) > abs(p.y);
                    float2 edge = side ? float2(sign(p.x) * 0.53, clamp(p.y, -0.43, 0.43))
                                       : float2(clamp(p.x, -0.43, 0.43), sign(p.y) * 0.53);
                    float2 tangent = side ? float2(0.0, 0.16) : float2(0.16, 0.0);
                    half3 center = fieldColor(edge);
                    half3 before = fieldColor(edge - tangent);
                    half3 after = fieldColor(edge + tangent);
                    float spread = max(colorDifference(center, before), colorDifference(center, after));
                    float stable = 1.0 - smoothstep(0.025, 0.10, spread);
                    half3 edgeTone = (before + center * 2.0 + after) * 0.25;
                    // Continue diffusing busy strips, so contrast from a repeated pattern
                    // cannot reappear after the local continuation has softened it.
                    half3 distant = mix(fieldColor(p), edgeTone, stable);
                    field = mix(field, distant, extension);
                }
                // Suppress residual glints on plain sleeves while keeping distinct edge colors.
                float deviation = colorDifference(field, half3(ground));
                float suppression = profile.x * (1.0 - smoothstep(0.07, 0.16, deviation));
                return mix(field, half3(ground), suppression);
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

            half3 sourceColor(float2 at) {
                half4 pixel = original.eval(clamp(at, float2(0.5), originalSize - 0.5));
                return pixel.rgb + half3(9.0 / 255.0) * (1.0 - pixel.a);
            }

            half3 extendRealMargin(half3 fill, float2 p, float distance, float confidence) {
                if (confidence <= 0.0) return fill;
                float2 at = crop.xy + (p + 0.5) * crop.zw;
                float2 available = min(at, originalSize - at) / crop.zw;
                float extent = min(available.x, available.y);
                float weight = confidence * smoothstep(0.0, 0.04, extent) * (1.0 - smoothstep(0.08, 0.25, distance));
                if (weight <= 0.0) return fill;
                float2 tap = crop.zw * mix(0.004, 0.040, smoothstep(0.025, 0.30, distance));
                half3 actual = (4.0 * sourceColor(at) + sourceColor(at + float2(tap.x, 0.0)) +
                    sourceColor(at - float2(tap.x, 0.0)) + sourceColor(at + float2(0.0, tap.y)) +
                    sourceColor(at - float2(0.0, tap.y))) * 0.125;
                float3 difference = abs(float3(actual) - float3(fill));
                float disagreement = max(difference.r, max(difference.g, difference.b));
                return mix(fill, actual, weight * (1.0 - smoothstep(0.16, 0.34, disagreement)));
            }

            half3 extendedContinuation(float2 p, float distance, out float2 localGrain) {
                const float side = ${COVER_SAMPLE_SIZE}.0;
                half3 fill = sampleAmbient(p, distance);
                localGrain = float2(0.0);
                if (hasAdaptiveEdges < 0.5 || distance <= 0.0 || distance >= 0.64) return fill;

                bool vertical = abs(p.x) > abs(p.y);
                float along = (vertical ? p.y : p.x) + 0.5;
                float corner = smoothstep(0.0, 0.12, min(along, 1.0 - along));
                float support = corner * smoothstep(0.0, 0.05, distance) *
                    (1.0 - smoothstep(0.18, 0.64, distance));
                if (support <= 0.0) return fill;
                float edge = vertical ? (p.x < 0.0 ? 0.0 : 1.0) : (p.y < 0.0 ? 2.0 : 3.0);
                float2 row = float2(clamp(along * side, 0.5, side - 0.5), edge + 0.5);
                float3 materialInfo = adaptiveEdges.eval(row).rgb;
                localGrain = float2(materialInfo.r, materialInfo.g * support);
                return extendRealMargin(fill, p, distance, materialInfo.b * support);
            }

            half3 surfaceDetail(float2 pixel, float sector) {
                // Each tile spans two cells. Overlap neighbors at a fixed aspect to hide the grid.
                float roughness = smoothstep(0.42, 0.90, profile.y);
                float cellSize = clamp(anchor.z * (${MATERIAL_SWATCH}.0 / (2.0 * ${COVER_SAMPLE_SIZE}.0)),
                    2.5, mix(4.5, 7.0, roughness));
                float2 grid = pixel / cellSize;
                float2 cell = floor(grid);
                float2 weight = smoothstep(float2(0.0), float2(1.0), fract(grid));
                half3 upper = mix(swatch(cell, grid, sector),
                    swatch(cell + float2(1, 0), grid, sector), weight.x);
                half3 lower = mix(swatch(cell + float2(0, 1), grid, sector),
                    swatch(cell + float2(1, 1), grid, sector), weight.x);
                return mix(upper, lower, weight.y);
            }

            float3 adjustBackdrop(float3 color) {
                bool darken = backdropTone.x > 0.5;
                float luminance = dot(color, float3(0.2126, 0.7152, 0.0722));
                float value = darken ? luminance : 1.0 - luminance;
                float above = max(0.0, value - backdropTone.y);
                if (above <= 0.0) return color;
                float mapped = value - above + above / (1.0 + backdropTone.z * above);
                return darken ? color * (mapped / value) : mix(color, float3(1.0), (value - mapped) / value);
            }

            float3 decodeSrgb(float3 color) {
                return mix(color / 12.92, pow((color + 0.055) / 1.055, float3(2.4)), step(0.04045, color));
            }

            float3 encodeSrgb(float3 color) {
                return mix(color * 12.92, 1.055 * pow(color, float3(1.0 / 2.4)) - 0.055, step(0.0031308, color));
            }

            half4 main(float2 pixel) {
                float2 cropRatio = crop.zw / max(crop.z, crop.w);
                float2 p = (pixel - anchor.xy) / (anchor.z * cropRatio);
                float radius = max(abs(p.x), abs(p.y));
                float2 uv = p + 0.5;
                half2 matte = detailMask.eval(clamp(uv, 0.0, 1.0) * ${COVER_SAMPLE_SIZE}.0).rg;
                half weight = 0.0;
                half3 coverColor = half3(0.0);
                if (radius < 0.5) {
                    weight = matte.r;
                    half4 cover = original.eval(crop.xy + uv * crop.zw);
                    coverColor = cover.rgb + half3(9.0 / 255.0) * (1.0 - cover.a);
                    if (weight >= 1.0) return half4(coverColor, 1.0);
                }
                // Smooth scenes use only a trace. Actual grain can stay visible across the page.
                float farTexture = mix(0.20, 0.78, smoothstep(0.42, 0.90, profile.y));
                float textureEnvelope = mix(1.0, farTexture, smoothstep(0.52, 1.30, radius));
                float joinTexture = mix(0.22, 1.0, matte.g);
                textureEnvelope *= mix(joinTexture, 1.0, smoothstep(0.50, 0.76, radius));
                float distance = length(max(abs(p) - 0.5, 0.0));
                half3 background = broadColor(p);
                float2 localGrain = float2(0.0);
                if (radius > 0.34 && distance < 0.74) {
                    float seam = smoothstep(0.34, 0.47, radius);
                    half3 continuation = extendedContinuation(p, distance, localGrain);
                    float falloff = smoothstep(0.02, mix(0.70, 0.49, profile.x), distance);
                    float strength = (1.0 - falloff) * mix(0.91, 0.60, profile.x);
                    background = mix(background, continuation, strength * seam);
                }
                half3 detail = surfaceDetail(pixel, -1.0) * (profile.y * textureEnvelope);
                if (localGrain.y > 0.0) {
                    float sector = mod(atan(p.y, p.x) * (4.0 / 3.14159265) + 8.0, 8.0);
                    float regionalGain = mix(profile.y * 0.26, max(0.53, profile.y * 1.25), localGrain.x);
                    half3 nearby = surfaceDetail(pixel, sector) * (regionalGain * textureEnvelope);
                    detail = mix(detail, nearby, localGrain.y * 0.75);
                }
                background = clamp(background + detail, 0.0, 1.0);
                // Blend explicitly in linear light on both tagged and untagged Skia surfaces.
                if (backdropTone.z > 0.0) background = half3(encodeSrgb(adjustBackdrop(decodeSrgb(background))));
                if (weight <= 0.0) return half4(background, 1.0);
                // Blending in linear light avoids a dark fringe on light artwork.
                half3 mixed = half3(encodeSrgb(mix(decodeSrgb(background), decodeSrgb(coverColor), weight)));
                return half4(mixed, 1.0);
            }
        """.trimIndent())
    }
}
