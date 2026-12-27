// SPDX-License-Identifier: AGPL-3.0-only
// Defaults and size presets from react-full/states/configAtoms and PrebuiltLyricPlayer (4d8e027).
package io.github.gaboron.amllspw.ui

import androidx.compose.ui.text.font.FontFamily
import io.github.gaboron.amllspw.lyrics.JapaneseRubyMode

internal enum class OriginalFont(val label: String, val family: FontFamily?) {
    SYSTEM("系统默认", null), SANS("无衬线", FontFamily.SansSerif), SERIF("衬线", FontFamily.Serif),
    MONO("等宽", FontFamily.Monospace)
}

internal enum class OriginalSpacing(val label: String, val em: Float) {
    NORMAL("标准", 0f), OPEN("宽", .05f), WIDE("加宽", .1f), COMPACT("紧凑", -.025f)
}

internal enum class OriginalControls(val label: String) {
    BUTTONS("播放按钮"), SPECTRUM("频谱"), NONE("隐藏")
}

internal enum class OriginalBackground(val label: String) {
    MESH("Mesh"), PIXI("Pixi"), ISOLATION("Isolation"), TITANIUM("Titanium"), SOLID("纯色")
}

internal enum class OriginalFrequencyRange(val label: String, val low: Int, val high: Int) {
    VOCAL("80–2000 Hz", 80, 2000), LOW("40–400 Hz", 40, 400), FULL("40–16000 Hz", 40, 16000)
}

internal data class OriginalEffects(
    val frameRate: Int = 60,
    val scale: Float = 1f,
    val lightWave: Boolean = false,
    val isolationDither: Boolean = true,
    val titaniumDither: Boolean = true,
    val grain: Int = 70,
    val sparkle: Int = 75,
    val sheen: Int = 50,
    val metalness: Int = 35,
    val crestShiftMs: Int = 2000,
)

internal enum class OriginalSize(val label: String, private val ratio: Float, private val minimum: Int) {
    TINY("极小", .025f, 10), EXTRA_SMALL("很小", .03f, 10), SMALL("小", .04f, 12),
    MEDIUM("中", .05f, 14), LARGE("大", .06f, 16), EXTRA_LARGE("很大", .07f, 18), HUGE("极大", .08f, 20);

    fun sp(width: Float, height: Float) = maxOf(minimum, (maxOf(height, width / 2) * ratio).toInt())
}

internal enum class OriginalCover(val label: String) {
    AUTO("视频沉浸"), NORMAL("普通"), IMMERSIVE("沉浸")
}

/** Session-local, deliberately independent of both host config reloads and asynchronous font callbacks. */
internal data class OriginalSettings(
    val remainingTime: Boolean = true,
    val translation: Boolean = true,
    val romanization: Boolean = true,
    val romanizationFirst: Boolean = false,
    val blur: Boolean = true,
    val advancedShading: Boolean = false,
    val frostedFill: Boolean = false,
    val scale: Boolean = true,
    val spring: Boolean = true,
    val hidePassed: Boolean = false,
    val fadeWidth: Float = .5f,
    val size: OriginalSize = OriginalSize.MEDIUM,
    val font: OriginalFont = OriginalFont.SYSTEM,
    val weight: LyricFontWeight = LyricFontWeight.SEMIBOLD,
    val spacing: OriginalSpacing = OriginalSpacing.NORMAL,
    val controls: OriginalControls = OriginalControls.BUTTONS,
    val background: OriginalBackground = OriginalBackground.MESH,
    val staticBackground: Boolean = false,
    val effects: OriginalEffects = OriginalEffects(),
    val cover: OriginalCover = OriginalCover.AUTO,
    val showTitle: Boolean = true,
    val showArtist: Boolean = true,
    val showAlbum: Boolean = false,
    val showVolume: Boolean = true,
    val showButtons: Boolean = true,
    val mirrorSpectrum: Boolean = false,
    val frequencyRange: OriginalFrequencyRange = OriginalFrequencyRange.VOCAL,
) {
    fun renderOptions() = RenderOptions(
        original = this, rebuildPlayerPage = true, centerCoverWithoutLyrics = true,
        animatedCover = true, hdrLyrics = false,
        hideFooter = true, hidePoetry = true, hidePassed = hidePassed,
        translation = translation, romanization = romanization, romanizationFirst = romanizationFirst,
        japaneseRubyMode = JapaneseRubyMode.OFF,
        blur = blur, advancedShading = advancedShading, frostedFill = frostedFill, scale = scale, spring = spring,
        typography = LyricTypography(weight, bundledFamily = font.family, letterSpacingEm = spacing.em),
    )
}

internal fun RenderOptions.forSession(original: OriginalSettings?): RenderOptions =
    original?.renderOptions()?.copy(dynamicVolume = dynamicVolume, immersivePlayer = immersivePlayer)?.withBadApple(badApple) ?: this
