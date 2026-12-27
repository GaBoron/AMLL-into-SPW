package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.lyrics.JapaneseRubyMode
import io.github.gaboron.amllspw.lyrics.TranslationSelection

internal data class RenderOptions(
    val original: OriginalSettings? = null,
    val blur: Boolean = true,
    val advancedShading: Boolean = false,
    val frostedFill: Boolean = false,
    val scale: Boolean = true,
    val glow: Boolean = true,
    val spring: Boolean = true,
    val background: Boolean = false,
    val hidePassed: Boolean = false,
    val hideFooter: Boolean = false,
    val hidePoetry: Boolean = false,
    val translation: Boolean = true,
    val romanizationFirst: Boolean = false,
    val translationLanguage: String = TranslationSelection.DEFAULT_LANGUAGE,
    val romanization: Boolean = true,
    val japaneseRubyMode: JapaneseRubyMode = JapaneseRubyMode.DEFAULT,
    val automaticCantoneseRuby: Boolean = false,
    val automaticKoreanRuby: Boolean = false,
    val automaticVocalRoles: Boolean = false,
    val rebuildPlayerPage: Boolean = false,
    val immersivePlayer: Boolean = false,
    val centerCoverWithoutLyrics: Boolean = false,
    val immersiveCover: Boolean = false,
    val animatedCover: Boolean = false,
    val enhancedFlow: Boolean = false,
    val flowMouseDisturbance: Boolean = false,
    val flowBassDisturbance: Boolean = false,
    val reducedMotion: Boolean = false,
    val lyricTransitionMotion: Boolean = true,
    val backgroundMotion: Boolean = true,
    val coverMotion: Boolean = true,
    val playerUiMotion: Boolean = true,
    val popupMotion: Boolean = true,
    val glassBlur: Boolean = true,
    val coloredLyrics: Boolean = false,
    val dynamicVolume: Boolean = false,
    val stage: PlayerStage = PlayerStage.DEFAULT,
    val badApple: Boolean = false,
    val rainbowLyrics: Boolean = false,
    val orbitLyrics: Boolean = false,
    val hdrLyrics: Boolean = true,
    val brightHdrLyrics: Boolean = false,
    val typography: LyricTypography = LyricTypography(),
) {
    val usesColoredInk: Boolean get() = coloredLyrics || rainbowLyrics
    val requestsHdr: Boolean get() = hdrLyrics || brightHdrLyrics

    // Low-performance mode (reducedMotion) acts as a unified master override over per-part motion and glass effects.
    val effectiveBlur: Boolean get() = !reducedMotion && blur
    val effectiveScale: Boolean get() = !reducedMotion && scale
    val effectiveGlow: Boolean get() = !reducedMotion && glow
    val effectiveSpring: Boolean get() = !reducedMotion && spring
    val effectiveLyricTransitionMotion: Boolean get() = !reducedMotion && lyricTransitionMotion
    val effectiveBackgroundMotion: Boolean get() = !reducedMotion && backgroundMotion
    val effectiveCoverMotion: Boolean get() = !reducedMotion && coverMotion
    val effectivePlayerUiMotion: Boolean get() = !reducedMotion && playerUiMotion
    val effectivePopupMotion: Boolean get() = !reducedMotion && popupMotion
    val effectiveGlassBlur: Boolean get() = !reducedMotion && glassBlur

    // Apply to the effective page only. Keep the stored layout, colors and HDR choices intact.
    fun withStage(style: PlayerStage) = if (style == PlayerStage.DEFAULT) this else copy(
        stage = style, rebuildPlayerPage = true, immersiveCover = false,
        blur = blur && style != PlayerStage.TAPE && style != PlayerStage.COMIC,
        advancedShading = advancedShading && style != PlayerStage.TAPE && style != PlayerStage.COMIC,
        frostedFill = frostedFill && style != PlayerStage.TAPE && style != PlayerStage.COMIC,
        glow = glow && style != PlayerStage.TAPE && style != PlayerStage.COMIC,
        typography = when (style) {
            PlayerStage.VINYL -> typography.copy(letterSpacingEm = .055f)
            PlayerStage.SUNLIT -> typography.copy(auxiliarySizeEm = .74f)
            PlayerStage.TAPE, PlayerStage.POSTER, PlayerStage.COMIC -> if (typography.weight == LyricFontWeight.DEFAULT)
                typography.copy(weight = LyricFontWeight.BOLD, bundledFamily = null) else typography
            else -> typography
        },
    )

    fun withBadApple(enabled: Boolean) = if (!enabled) this else copy(
        badApple = true, rebuildPlayerPage = true, coloredLyrics = false, rainbowLyrics = false,
        hdrLyrics = false, brightHdrLyrics = false, blur = false, advancedShading = false, frostedFill = false, glow = false,
    )

    fun fadePixels(em: Float) = (em * (original?.fadeWidth ?: .5f)).coerceAtLeast(.001f)
}
