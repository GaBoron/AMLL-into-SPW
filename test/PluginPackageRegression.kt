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

    // Simulate an upgrade with two live plugin class loaders and no development
    // classpath. Only Kotlin comes from the simulated host.
    val stdlib = Unit::class.java.protectionDomain.codeSource.location
    fun open() = URLClassLoader(arrayOf(classes, stdlib), ClassLoader.getPlatformClassLoader())
    fun read(loader: ClassLoader) {
        val reader = loader.loadClass("io.github.gaboron.amllspw.lyrics.TtmlReader")
        val xml = """<tt><body><div><p begin="0s" end="1s">春🌱</p></div></body></tt>"""
        val document = checkNotNull(reader.getMethod("read", String::class.java)
            .invoke(reader.getConstructor().newInstance(), xml))
        val lines = document.javaClass.getMethod("getLines").invoke(document) as List<*>
        val line = checkNotNull(lines.single())
        check(line.javaClass.getMethod("getText").invoke(line) == "春🌱")
    }
    open().use { first ->
        read(first)
        open().use { second -> read(second) }
        read(first)
    }
    println("Packaged core: isolated class loaders, concurrent reload and TTML parsing passed")
}
