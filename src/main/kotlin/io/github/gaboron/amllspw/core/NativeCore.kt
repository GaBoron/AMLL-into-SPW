package io.github.gaboron.amllspw.core

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** A native library belongs to one class loader. Never share the loaded path with
 * an outgoing plugin instance during a Workshop reload. */
internal object NativeCore {
    private val owner = ProcessHandle.current().pid()

    init {
        val os = System.getProperty("os.name")
        val platform = when {
            os.startsWith("Windows", true) -> "windows"
            os.equals("Linux", true) -> "linux"
            else -> error("AMLL 不支持当前系统 $os")
        }
        val arch = when (val name = System.getProperty("os.arch")) {
            "amd64", "x86_64" -> "x64"
            "aarch64", "arm64" -> "arm64"
            else -> error("AMLL 不支持当前架构 $name")
        }
        val file = System.mapLibraryName("amll_core")
        val resource = "/native/core/$platform-$arch/$file"
        checkNotNull(javaClass.getResourceAsStream(resource)) { "缺少 AMLL 核心 $resource，请安装对应平台的插件包" }.use { source ->
            val windows = platform == "windows"
            val directory = if (windows) windowsDirectory() else Path.of(System.getProperty("java.io.tmpdir"))
            val target = Files.createTempFile(directory, "amll-$owner-", "-$file")
            try {
                Files.newOutputStream(target).use(source::copyTo)
                System.load(target.toAbsolutePath().toString())
            } finally {
                // Linux can unlink a mapped library. Windows keeps it locked until process exit.
                runCatching { Files.deleteIfExists(target) }
            }
        }
    }

    private fun windowsDirectory(): Path {
        val directory = Path.of(System.getProperty("java.io.tmpdir")).resolve("amll-into-spw-core")
        Files.createDirectories(directory)
        check(Files.isDirectory(directory, NOFOLLOW_LINKS))
        val name = Regex("""amll-([1-9][0-9]*)-[0-9]+-amll_core\.dll""")
        Files.newDirectoryStream(directory).use { paths ->
            for (path in paths) {
                val pid = name.matchEntire(path.fileName.toString())?.groupValues?.get(1)?.toLongOrNull() ?: continue
                if (pid == owner || !Files.isRegularFile(path, NOFOLLOW_LINKS)) continue
                runCatching {
                    if (ProcessHandle.of(pid).isEmpty) Files.deleteIfExists(path)
                }
            }
        }
        return directory
    }

    fun load() = Unit
}
