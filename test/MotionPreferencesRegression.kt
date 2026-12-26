package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.google.gson.JsonParser
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.gaboron.amllspw.host.AmllPreferences
import io.github.gaboron.amllspw.ui.LocalPlayerGlassBlur
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.playerGlassSurface
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifyMotionPreferences() {
    val json = checkNotNull(AmllPreferences::class.java.getResourceAsStream("/preference_config.json"))
        .bufferedReader(Charsets.UTF_8).use { it.readText() }
    val configs = JsonParser.parseString(json).asJsonObject.getAsJsonArray("configs")
    check(configs.none { it.asJsonObject.get("title").asString == "动态效果" }) {
        "Obsolete 动态效果 group still present in preference_config.json"
    }
    val group = configs.single { it.asJsonObject.get("title").asString == "动效和性能" }.asJsonObject
    val prefs = group.getAsJsonArray("preferences").map { it.asJsonObject }
    val keys = prefs.map { it.get("key").asString }
    val expected = listOf(
        "reduced_motion", "blur", "scale", "glow", "spring",
        "lyric_transition_motion", "background_motion", "cover_motion",
        "player_ui_motion", "popup_motion", "glass_blur",
    )
    check(keys == expected) { "Unexpected motion preference keys: $keys" }
    check(prefs.first().get("title").asString == "低性能模式")
    check(!prefs.first().get("default_value").asBoolean)
    check(prefs.drop(1).all { it.get("default_value").asBoolean })

    val defaults = RenderOptions()
    check(!defaults.reducedMotion)
    check(defaults.effectiveBlur && defaults.effectiveScale && defaults.effectiveGlow && defaults.effectiveSpring)
    check(defaults.effectiveLyricTransitionMotion && defaults.effectiveBackgroundMotion && defaults.effectiveCoverMotion)
    check(defaults.effectivePlayerUiMotion && defaults.effectivePopupMotion && defaults.effectiveGlassBlur)

    val lowPerf = RenderOptions(reducedMotion = true)
    check(!lowPerf.effectiveBlur && !lowPerf.effectiveScale && !lowPerf.effectiveGlow && !lowPerf.effectiveSpring)
    check(!lowPerf.effectiveLyricTransitionMotion && !lowPerf.effectiveBackgroundMotion && !lowPerf.effectiveCoverMotion)
    check(!lowPerf.effectivePlayerUiMotion && !lowPerf.effectivePopupMotion && !lowPerf.effectiveGlassBlur)

    val partial = RenderOptions(backgroundMotion = false, glassBlur = false)
    check(!partial.effectiveBackgroundMotion && !partial.effectiveGlassBlur)
    check(partial.effectiveBlur && partial.effectiveCoverMotion && partial.effectivePlayerUiMotion && partial.effectivePopupMotion)

    // Verify lightweight glass fallback renders opaque-enough surface pixels without backdrop blur.
    val scene = ImageComposeScene(width = 160, height = 100) {
        val backdrop = rememberLayerBackdrop()
        CompositionLocalProvider(LocalPlayerGlassBlur provides false) {
            Box(Modifier.fillMaxSize().background(Color.Red)) {
                Box(Modifier.size(120.dp, 60.dp).playerGlassSurface(backdrop, dark = true,
                    shape = { RoundedCornerShape(16.dp) }, optics = { 1f }, frost = { 12f }, opacity = { 1f }))
            }
        }
    }
    try {
        scene.render(0L).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val center = pixels.getColor(60, 30)
                val red = (center ushr 16) and 255
                val green = (center ushr 8) and 255
                val blue = center and 255
                check(red < 80 && green < 60 && blue < 60) {
                    "Expected dark translucent fallback card over red background, got rgb=($red,$green,$blue)"
                }
            }
        }
    } finally {
        scene.close()
    }
}
