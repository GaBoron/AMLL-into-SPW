package io.github.gaboron.amllspw.ui

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Typeface
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontVariation

/** One shared variable font resource; Compose retains system fallback for missing glyphs. */
internal object SourceHanSansFont {
    private const val RESOURCE = "/fonts/SourceHanSansSC-VF.ttf"
    private val base by lazy {
        val bytes = checkNotNull(SourceHanSansFont::class.java.getResourceAsStream(RESOURCE)) {
            "Missing bundled lyric font: $RESOURCE"
        }.use { it.readBytes() }
        Data.makeFromBytes(bytes).use { data -> checkNotNull(FontMgr.default.makeFromData(data)) }
    }

    fun family(weight: FontWeight): FontFamily {
        val native = base.makeClone(arrayOf(FontVariation("wght", weight.weight.toFloat())))
        return FontFamily(Typeface(native, "io.github.gaboron.amllspw$RESOURCE#wght=${weight.weight}"))
    }
}
