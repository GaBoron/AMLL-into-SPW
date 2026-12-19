package io.github.gaboron.amllspw.verify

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
import java.util.zip.ZipInputStream

internal fun verifyDiagnostics() {
    check(Modifier.isStatic(DiagnosticActions::class.java.getMethod("exportLogs").modifiers))
    val output = System.getenv("AMLL_TEST_OUTPUT")?.let(Path::of)
    val temp = if (output != null) Files.createTempDirectory(output, "logs-")
        else Files.createTempDirectory("amll-native-log-test-")
    try {
        val root = temp.resolve("diagnostics")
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
        daily.close()
        files.close()
        val full = root.resolve("full")
        DiagnosticFiles(full).use { target ->
            target.append("source")
            Files.createDirectories(full)
            Files.writeString(full.resolve("exports"), "blocked")
            check(runCatching { target.export() }.isFailure)
            check(Files.readString(full.resolve("exports")) == "blocked")
            target.close()
            check(Files.list(full.resolve("logs")).use { Files.readString(it.findFirst().get()) } == "source")
        }
    } finally {
        // Only the sandbox created by this test. Never walk through symlinks.
        if (output == null) Files.walk(temp).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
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
    val archive = logger.export()
    logger.stop()
    val text = readArchive(archive).values.single()
    check("normal-event" in text && "detail-event" in text && "debug-event" in text && "debug-includes-detail" in text)
    check(text.split("export-event").size == 2 && "IllegalArgumentException" in text && "secret" !in text)
    check("verifyLogLevels" in text)
    check("日志会话结束" in readArchive(logger.export()).values.single())
    files.close()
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
    val link = runCatching { Files.createSymbolicLink(name(), unrelated) }.getOrElse { failure ->
        if (failure !is java.nio.file.FileSystemException || !System.getProperty("os.name").startsWith("Windows")) throw failure
        println("Diagnostics symlink check skipped (Windows link privilege unavailable)")
        null
    }
    val directory = Files.createDirectory(name())
    val expired = oldLog(8)
    val recent = oldLog(6)
    files.maintain(now = now)
    check(Files.notExists(expired) && Files.exists(recent))
    files.append("a".repeat((2 * 1024 * 1024)))
    files.append("rotated")
    val archive = files.export()
    val contents = readArchive(archive)
    check(contents.size == 3 && "rotated" in contents.values && "private" !in contents.values)
    check(contents.values.maxOf { it.length } == (2 * 1024 * 1024))
    repeat(8) { oldLog(2) }
    files.maintain()
    check(Files.notExists(recent) && Files.list(logs).use { it.count() } == 8L + if (link == null) 2 else 3)
    files.maintain(now = now.plus(10, ChronoUnit.DAYS))
    check(Files.list(logs).use { it.toList().toSet() } == setOfNotNull(link, directory, unrelated))
    check(Files.readString(unrelated) == "private" && Files.exists(archive))
    files.close()
}

private fun readArchive(path: Path): Map<String, String> = ZipInputStream(Files.newInputStream(path)).use { zip ->
    buildMap {
        while (true) {
            val entry = zip.nextEntry ?: break
            put(entry.name, zip.readBytes().decodeToString())
        }
    }
}
