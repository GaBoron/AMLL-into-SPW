@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)
package io.github.gaboron.amllspw.verify

import com.xuncorp.spw.workshop.api.Channel
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.SpwPlugin

import java.net.URI
import java.net.URLClassLoader
import java.nio.file.Path

/** The normal test classpath already contains ASM and would hide a broken installation. */
internal fun verifyPluginPackage(archive: String) {
    val classes = URI.create("jar:${Path.of(archive).toUri()}!/classes/").toURL()
    verifyHostTransport(classes)
    verifyDeleteAfterUnload(classes)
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

/** SPW 1.20 ships a stripped JVM. A missing HTTP module must not prevent the consent UI from starting. */
private fun pluginLoader(classes: java.net.URL): URLClassLoader {
    val host = object : ClassLoader(SpwPlugin::class.java.classLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name.startsWith("java.net.http.") || name.startsWith("io.github.gaboron.amllspw."))
                throw ClassNotFoundException(name)
            return super.loadClass(name, resolve)
        }
    }
    return URLClassLoader(arrayOf(classes), host)
}

private fun verifyHostTransport(classes: java.net.URL) {
    pluginLoader(classes).use { loader ->
        val transport = loader.loadClass("io.github.gaboron.amllspw.telemetry.Transport")
        check(transport.classLoader === loader)
        transport.getConstructor().newInstance()
        check(loader.findResource("amll/privacy.md") != null)
    }
}

/** PF4J can delete an inactive plugin after its archive has already been unloaded. */
private fun verifyDeleteAfterUnload(classes: java.net.URL) {
    val plugin = pluginLoader(classes).use { loader ->
        check(loader.findResource("io/github/gaboron/amllspw/telemetry/Telemetry.class") != null)
        val type = loader.loadClass("io.github.gaboron.amllspw.host.AmllPlugin")
        check(type.classLoader === loader)
        val context = PluginContext("amll", "1.3.3", "plugin", "1.20.0", Channel.Steam)
        type.getConstructor(PluginContext::class.java).newInstance(context) as SpwPlugin
    }
    plugin.delete()
    plugin.stop()
    plugin.update()
    plugin.delete()
}
