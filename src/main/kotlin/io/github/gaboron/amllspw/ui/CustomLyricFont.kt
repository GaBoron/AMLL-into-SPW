package io.github.gaboron.amllspw.ui

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Typeface
import io.github.gaboron.amllspw.core.NativeCore
import io.github.gaboron.amllspw.core.NativeHandle
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontVariation
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

/** A loaded family owns its native typeface for as long as cached text layouts use it. */
internal class CustomLyricFont(val name: String, val family: FontFamily, val weight: FontWeight, val style: FontStyle)

private object NativeFonts {
    init { NativeCore.load() }
    external fun create(): Long
    external fun release(id: Long)

    /** Always fills the face descriptor. Only a changed file transfers a new buffer to Skia. */
    external fun resolve(id: Long, path: String, requested: Int, face: IntArray): ByteArray?
}

private data class Selection(val index: Int, val weight: Int, val italic: Boolean, val variable: Boolean)

/** Called on the preferences worker. Rust owns file revisions, validation and face selection. */
internal class CustomLyricFontLoader : AutoCloseable {
    private var cache: NativeHandle? = null
    private var data: Data? = null
    private var selection: Selection? = null
    private var loaded: CustomLyricFont? = null

    fun fontName(file: Path, requested: LyricFontWeight): String =
        nativeFace(resolve(file, requested)).use { it.familyName }

    fun load(file: Path, requested: LyricFontWeight): CustomLyricFont {
        val chosen = resolve(file, requested)
        if (chosen == selection) loaded?.let { return it }
        val base = nativeFace(chosen)
        val native = if (chosen.variable) base.use {
            it.makeClone(arrayOf(FontVariation("wght", chosen.weight.toFloat())), chosen.index)
        } else base
        val result = try {
            // Files with identical family names must not collide in the host renderer.
            val alias = "io.github.gaboron.amllspw.custom-font-${identities.incrementAndGet()}"
            CustomLyricFont(native.familyName, FontFamily(Typeface(native, alias)), FontWeight(chosen.weight),
                if (chosen.italic) FontStyle.Italic else FontStyle.Normal)
        } catch (failure: Throwable) {
            native.close()
            throw failure
        }
        selection = chosen
        loaded = result
        return result
    }

    private fun resolve(file: Path, requested: LyricFontWeight): Selection {
        val engine = cache ?: NativeHandle(NativeFonts.create(), NativeFonts::release).also { cache = it }
        val face = IntArray(4)
        val bytes = engine.access {
            NativeFonts.resolve(it, file.toAbsolutePath().normalize().toString(), requested.value.toInt(), face)
        }
        if (bytes != null) {
            val opened = try {
                Data.makeFromBytes(bytes)
            } catch (failure: Throwable) {
                // Discard the native stamp if this buffer did not reach the renderer.
                clear()
                throw failure
            }
            data?.close()
            data = opened
            selection = null
            loaded = null
        }
        return Selection(face[0], face[1], face[2] != 0, face[3] != 0)
    }

    private fun nativeFace(face: Selection): org.jetbrains.skia.Typeface {
        val native = checkNotNull(FontMgr.default.makeFromData(checkNotNull(data), face.index)) { "字体文件损坏或格式不受支持" }
        try {
            require(native.glyphsCount > 0 && native.familyName.isNotBlank()) { "字体文件没有可用字形" }
        } catch (failure: Throwable) {
            native.close()
            throw failure
        }
        return native
    }

    fun clear() {
        cache?.close()
        cache = null
        data?.close()
        data = null
        selection = null
        loaded = null
    }

    override fun close() = clear()

    companion object {
        val EXTENSIONS = setOf("ttf", "otf", "ttc", "otc")
        private val identities = AtomicLong()
    }
}
