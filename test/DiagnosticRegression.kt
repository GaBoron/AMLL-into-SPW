package io.github.gaboron.amllspw.verify

import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.github.gaboron.amllspw.diagnostics.DiagnosticFiles
import io.github.gaboron.amllspw.diagnostics.DiagnosticLog
import io.github.gaboron.amllspw.diagnostics.NoLogsException
import io.github.gaboron.amllspw.host.DiagnosticActions
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

internal fun verifyDiagnostics() {
    check(Modifier.isStatic(DiagnosticActions::class.java.getMethod("exportLogs").modifiers))
    Jimfs.newFileSystem(Configuration.windows()).use { fs ->
        val root = fs.getPath("C:/diagnostics")
        verifyLogLevels(root)
        verifyLogRetention(root.resolve("rotation"))
        val daily = DiagnosticFiles(root.resolve("daily"))
        val now = Instant.now()
        daily.append("day-one", now)
        daily.append("day-two", now.plus(1, ChronoUnit.DAYS))
        check(readArchive(daily.export()).values.toSet() == setOf("day-one", "day-two"))
        val blocked = Files.createDirectories(root.resolve("blocked"))
        Files.writeString(blocked.resolve("logs"), "do not overwrite")
        val files = DiagnosticFiles(blocked)
        files.append("write failed")
        check(readArchive(files.export()) == mapOf("unsaved.log" to "write failed"))
        files.maintain(now = now.plus(8, ChronoUnit.DAYS))
        check(runCatching { files.export() }.exceptionOrNull() is NoLogsException)
    }

    // One data block is enough for the log but leaves no space to write the archive.
    val small = Configuration.windows().toBuilder().setBlockSize(4096).setMaxSize(4096).build()
    Jimfs.newFileSystem(small).use { fs ->
        val root = fs.getPath("C:/full")
        val files = DiagnosticFiles(root)
        files.append("source")
        check(runCatching { files.export() }.exceptionOrNull() is java.io.IOException)
        check(Files.list(root.resolve("exports")).use { it.count() } == 0L)
        check(Files.list(root.resolve("logs")).use { Files.readString(it.findFirst().get()) } == "source")
    }
    println("Diagnostics: levels, privacy, rotation, ownership, immediate export and storage failures passed")
}

private fun verifyLogLevels(root: Path) {
    val files = DiagnosticFiles(root)
    check(runCatching { files.export() }.exceptionOrNull() is NoLogsException)
    val logger = DiagnosticLog(files)
    logger.start("1.0.0", "test")
    logger.info("normal-event")
    logger.detail { error("normal level evaluated detail") }
    logger.configure("detailed")
    logger.detail { "detail-event" }
    logger.debug { error("detailed level evaluated debug") }
    logger.configure("debug")
    logger.debug { "debug-event" }
    logger.detail { "debug-includes-detail" }
    logger.configure("unknown")
    logger.detail { error("invalid level should reset to normal") }
    val failure = IllegalStateException("secret lyrics", IllegalArgumentException("https://example.org/?token=secret"))
    repeat(3) { logger.error("export-event", failure) }
    val archive = logger.export().get(5, TimeUnit.SECONDS)
    logger.stop()
    val text = readArchive(archive).values.single()
    check("normal-event" in text && "detail-event" in text && "debug-event" in text && "debug-includes-detail" in text)
    check(text.split("export-event").size == 2 && "IllegalArgumentException" in text && "secret" !in text)
    check("verifyLogLevels" in text)
    check("日志会话结束" in readArchive(logger.export().get(5, TimeUnit.SECONDS)).values.single())
}

private fun verifyLogRetention(root: Path) {
    val files = DiagnosticFiles(root)
    val logs = Files.createDirectories(root.resolve("logs"))
    val now = Instant.now()
    fun name() = logs.resolve("amll-${ProcessHandle.current().pid()}-${UUID.randomUUID()}.log")
    fun oldLog(days: Long): Path {
        val path = Files.writeString(name(), "old-$days")
        return Files.setLastModifiedTime(path, FileTime.from(now.minus(days, ChronoUnit.DAYS)))
    }
    val unrelated = Files.writeString(logs.resolve("amll-unrelated.log"), "private")
    val link = Files.createSymbolicLink(name(), unrelated)
    val directory = Files.createDirectory(name())
    val expired = oldLog(8)
    val recent = oldLog(6)
    files.maintain(now = now)
    check(Files.notExists(expired) && Files.exists(recent))
    files.append("a".repeat(DiagnosticFiles.MAX_BYTES))
    files.append("rotated")
    val archive = files.export()
    val contents = readArchive(archive)
    check(contents.size == 3 && "rotated" in contents.values && "private" !in contents.values)
    check(contents.values.maxOf { it.length } == DiagnosticFiles.MAX_BYTES)
    repeat(8) { oldLog(2) }
    files.maintain()
    check(Files.notExists(recent) && Files.list(logs).use { it.count() } == 8L + 3)
    files.maintain(now = now.plus(10, ChronoUnit.DAYS))
    check(Files.list(logs).use { it.toList().toSet() } == setOf(link, directory, unrelated))
    check(Files.readString(unrelated) == "private" && Files.exists(archive))
}

private fun readArchive(path: Path): Map<String, String> = ZipInputStream(Files.newInputStream(path)).use { zip ->
    buildMap {
        while (true) {
            val entry = zip.nextEntry ?: break
            put(entry.name, zip.readBytes().decodeToString())
        }
    }
}
