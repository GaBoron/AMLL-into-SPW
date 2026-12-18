package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.lyrics.TranslationSelection
import io.github.gaboron.amllspw.spectrum.VolumeMode

internal data class RenderOptions(
    val original: OriginalSettings? = null,
    val blur: Boolean = true,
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
    val automaticJapaneseRuby: Boolean = false,
    val automaticCantoneseRuby: Boolean = false,
    val automaticKoreanRuby: Boolean = false,
    val automaticVocalRoles: Boolean = false,
    val rebuildPlayerPage: Boolean = false,
    val centerCoverWithoutLyrics: Boolean = false,
    val immersiveCover: Boolean = false,
    val animatedCover: Boolean = false,
    val enhancedFlow: Boolean = false,
    val flowMouseDisturbance: Boolean = false,
    val flowBassDisturbance: Boolean = false,
    val reducedMotion: Boolean = false,
    val coloredLyrics: Boolean = false,
    val volumeMode: VolumeMode? = null,
    val rainbowLyrics: Boolean = false,
    val orbitLyrics: Boolean = false,
    val hdrLyrics: Boolean = true,
    val brightHdrLyrics: Boolean = false,
    val typography: LyricTypography = LyricTypography(),
) {
    val dynamicVolume: Boolean get() = volumeMode != null
    val usesColoredInk: Boolean get() = coloredLyrics || rainbowLyrics
    val requestsHdr: Boolean get() = hdrLyrics || brightHdrLyrics
    fun fadePixels(em: Float) = (em * (original?.fadeWidth ?: .5f)).coerceAtLeast(.001f)
}
