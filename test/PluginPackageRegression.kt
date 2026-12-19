package io.github.gaboron.amllspw.verify

import java.net.URI
import java.net.URLClassLoader
import java.nio.file.Path

/** The normal test classpath already contains ASM and would hide a broken installation. */
internal fun verifyPluginPackage(archive: String) {
    val classes = URI.create("jar:${Path.of(archive).toUri()}!/classes/").toURL()
    URLClassLoader(arrayOf(classes), ClassLoader.getPlatformClassLoader()).use { loader ->
        val target = "io/github/gaboron/amllspw/host/NativeLyricsTarget"
        val bytes = checkNotNull(loader.getResourceAsStream("$target.class")).use { it.readBytes() }
        val reader = loader.loadClass("org.objectweb.asm.ClassReader")
        val parsed = reader.getConstructor(ByteArray::class.java).newInstance(bytes)
        check(reader.getMethod("getClassName").invoke(parsed) == target)
    }
}
