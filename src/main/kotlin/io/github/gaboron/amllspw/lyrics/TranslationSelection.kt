package io.github.gaboron.amllspw.lyrics

import io.github.gaboron.amllspw.nativebridge.NativeCabinet

/** Rust returns an index, so the authored string never crosses the language border. */
internal object TranslationSelection {
    const val DEFAULT_LANGUAGE = "zh-CN"

    fun select(variants: List<LyricTranslation>, preferred: String = DEFAULT_LANGUAGE): String {
        if (variants.isEmpty()) return ""
        val winner = NativeCabinet.receipt(20, 4) {
            text(preferred)
            int(variants.size)
            for (variant in variants) { text(variant.language); bool(variant.text.isNotBlank()) }
        }.getInt()
        return variants.getOrNull(winner)?.text.orEmpty()
    }
}

internal fun LyricLine.displayTranslation(language: String = TranslationSelection.DEFAULT_LANGUAGE): String =
    if (translationVariants.isEmpty()) translation else TranslationSelection.select(translationVariants, language)
