package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.lyrics.TranslationSelection

internal enum class PlayerBackgroundMode(val setting: String) {
    NORMAL("normal"),
    SOLID("solid"),
    STATIC_COVER("static-cover");

    companion object {
        fun fromSetting(value: String): PlayerBackgroundMode = entries.firstOrNull { it.setting == value } ?: NORMAL
    }
}

internal data class RenderOptions(
    val blur: Boolean = true,
    val scale: Boolean = true,
    val glow: Boolean = true,
    val spring: Boolean = true,
    val background: Boolean = false,
    val hidePassed: Boolean = false,
    val hideFooter: Boolean = false,
    val hidePoetry: Boolean = false,
    val translation: Boolean = true,
    val translationLanguage: String = TranslationSelection.DEFAULT_LANGUAGE,
    val romanization: Boolean = true,
    val automaticJapaneseRuby: Boolean = false,
    val automaticCantoneseRuby: Boolean = false,
    val automaticKoreanRuby: Boolean = false,
    val automaticVocalRoles: Boolean = false,
    val rebuildPlayerPage: Boolean = false,
    val windowPlayerPage: Boolean = false,
    val bypassHostPlayerGlass: Boolean = false,
    val playerBackgroundMode: PlayerBackgroundMode = PlayerBackgroundMode.NORMAL,
    val directPlayerSurface: Boolean = false,
    val immersiveCover: Boolean = false,
    val reducedMotion: Boolean = false,
    val coloredLyrics: Boolean = false,
    val typography: LyricTypography = LyricTypography(),
)
