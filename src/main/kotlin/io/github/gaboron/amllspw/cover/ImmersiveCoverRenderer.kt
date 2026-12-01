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
    private data class Frame(val width: Float, val height: Float, val anchor: Rect,
        val tone: ImmersiveBackdropTone?, val materialOnly: Boolean)

    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()
    private var frame: Frame? = null
    private var shader: Shader? = null

    init {
        installTexture("original", cover.original)
        installTexture("colorField", cover.colorField)
        installTexture("detailMask", cover.detailMask)
        installTexture("edgeContinuation", cover.edgeContinuation)
        installTexture("material", cover.material)
        val crop = cover.crop
        builder.uniform("crop", crop.left, crop.top, crop.width, crop.height)
        builder.uniform("profile", cover.profile.groundWeight, cover.profile.textureGain)
        cover.surroundings.forEachIndexed { index, color ->
            builder.uniform("surrounding$index", component(color, 16) / 255f,
                component(color, 8) / 255f, component(color, 0) / 255f)
        }
    }

    private fun installTexture(name: String, bitmap: ImageBitmap) {
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
            image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR).use { shader ->
                builder.child(name, shader)
            }
        }
    }

    fun draw(canvas: Canvas, width: Float, height: Float, anchor: Rect, tone: ImmersiveBackdropTone? = null,
        materialOnly: Boolean = false, opacity: Float = 1f) {
        val next = Frame(width, height, anchor, tone, materialOnly)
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
        val (width, height, anchor, tone, materialOnly) = frame
        // A narrow viewport can collapse the layout slot. Keep the background defined in that case.
        builder.uniform("anchor", (anchor.left + anchor.right) / 2f, (anchor.top + anchor.bottom) / 2f,
            anchor.width.coerceAtLeast(1f))
        builder.uniform("viewport", width, height)
        builder.uniform("materialOnly", if (materialOnly) 1f else 0f)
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
            uniform shader edgeContinuation;
            uniform shader material;
            uniform float4 crop;
            uniform float3 anchor;
            uniform float2 viewport;
            uniform float2 profile;
            uniform float3 backdropTone;
            uniform float materialOnly;
            uniform float3 surrounding0;
            uniform float3 surrounding1;
            uniform float3 surrounding2;
            uniform float3 surrounding3;

            float3 cellRandom(float2 cell) {
                float3 h = fract(float3(cell.x, cell.y, cell.x) * float3(0.1031, 0.1030, 0.0973));
                h += dot(h, h.yzx + 33.33);
                return fract((h.xxy + h.yzz) * h.zyx);
            }

            half3 swatch(float2 cell, float2 grid) {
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
                return material.eval(patchOrigin + 0.5 + offset + uv * swatchSize).rgb - half3(128.0 / 255.0);
            }

            half3 broadColor(float2 pixel, float2 p) {
                float radius = max(abs(p.x), abs(p.y));
                float2 uv = smoothstep(float2(0.0), float2(1.0), pixel / viewport);
                half3 tone = mix(mix(surrounding0, surrounding1, uv.x), mix(surrounding2, surrounding3, uv.x), uv.y);
                float fade = mix(smoothstep(0.67, 1.45, radius), 1.0, profile.x);
                if (fade >= 1.0) return tone;
                half3 field = colorField.eval((p / 3.0 + 0.5) * ${COVER_FIELD_SIZE}.0).rgb;
                return mix(field, tone, fade);
            }

            half3 localContinuation(float2 p, float distance, half3 ground) {
                const float side = ${COVER_SAMPLE_SIZE}.0;
                // Reflect each axis independently, including at corners. Compression keeps the
                // samples in a narrow edge band as the broad color field takes over.
                float2 outside = max(abs(p) - 0.5, 0.0);
                float2 reflected = clamp(p, -0.5, 0.5) - sign(p) * (outside / (1.0 + 5.0 * outside));
                float2 uv = clamp((reflected + 0.5) * side, 0.5, side - 0.5);
                half3 edge = edgeContinuation.eval(uv).rgb;
                half3 soft = edgeContinuation.eval(uv + float2(0.0, side)).rgb;
                float blur = smoothstep(0.0, 0.32, distance);
                float strength = (1.0 - smoothstep(0.0, 0.62, distance)) * mix(0.82, 0.42, profile.x);
                return mix(ground, mix(edge, soft, blur), strength);
            }

            half3 surfaceDetail(float2 pixel) {
                // Each tile spans two cells. Overlap neighbors at a fixed aspect to hide the grid.
                float roughness = smoothstep(0.42, 0.90, profile.y);
                float cellSize = clamp(anchor.z * (${MATERIAL_SWATCH}.0 / (2.0 * ${COVER_SAMPLE_SIZE}.0)),
                    2.5, mix(4.5, 7.0, roughness));
                float2 grid = pixel / cellSize;
                float2 cell = floor(grid);
                float2 weight = smoothstep(float2(0.0), float2(1.0), fract(grid));
                half3 upper = mix(swatch(cell, grid),
                    swatch(cell + float2(1, 0), grid), weight.x);
                half3 lower = mix(swatch(cell + float2(0, 1), grid),
                    swatch(cell + float2(1, 1), grid), weight.x);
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
                if (materialOnly < 0.5 && radius < 0.5) {
                    weight = matte.r;
                    half4 cover = original.eval(crop.xy + uv * crop.zw);
                    coverColor = cover.rgb + half3(9.0 / 255.0) * (1.0 - cover.a);
                    if (weight >= 1.0) return half4(coverColor, 1.0);
                }
                // Smooth scenes use only a trace. Actual grain can stay visible across the page.
                float farTexture = mix(0.20, 0.78, smoothstep(0.42, 0.90, profile.y));
                float textureAmount = profile.y * mix(1.0, farTexture, smoothstep(0.52, 1.30, radius));
                float joinTexture = mix(0.22, 1.0, matte.g);
                textureAmount *= mix(joinTexture, 1.0, smoothstep(0.50, 0.76, radius));
                half3 background = broadColor(pixel, p);
                float distance = length(max(abs(p) - 0.5, 0.0));
                if (distance < 0.62 && radius > 0.34) {
                    half3 continuation = localContinuation(p, distance, background);
                    background = mix(background, continuation, smoothstep(0.34, 0.47, radius));
                }
                background = clamp(background + surfaceDetail(pixel) * textureAmount, 0.0, 1.0);
                // Untagged Skia surfaces can make the working-space transfer functions no-ops.
                if (backdropTone.z > 0.0) background = half3(encodeSrgb(adjustBackdrop(decodeSrgb(background))));
                if (weight <= 0.0) return half4(background, 1.0);
                // Blending in linear light avoids a dark fringe on light artwork.
                half3 mixed = fromLinearSrgb(mix(toLinearSrgb(background), toLinearSrgb(coverColor), weight));
                return half4(mixed, 1.0);
            }
        """.trimIndent())
    }
}
