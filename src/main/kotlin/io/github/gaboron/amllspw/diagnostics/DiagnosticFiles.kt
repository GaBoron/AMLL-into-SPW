package io.github.gaboron.amllspw.diagnostics

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** All operations run on the diagnostic worker. Only files produced by this writer are eligible. */
internal class DiagnosticFiles(private val root: Path) {
    private val directory = root.resolve("logs").toAbsolutePath().normalize()
    private val pid = ProcessHandle.current().pid()
    private var active: Path? = null
    private var rotateAt = Instant.MIN
    private var size = 0
    private var retryAfter = Instant.MIN
    private val unsaved = ArrayDeque<Pending>()

    private data class Pending(val time: Instant, val bytes: ByteArray)
    private data class Entry(val path: Path, val modified: Instant, val owner: Long)

    private fun entries(): List<Entry> {
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return emptyList()
        return Files.newDirectoryStream(directory).use { paths ->
            paths.mapNotNull { path ->
                val match = NAME.matchEntire(path.fileName.toString()) ?: return@mapNotNull null
                val owner = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val attrs = runCatching {
                    Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                }.getOrNull() ?: return@mapNotNull null
                if (!attrs.isRegularFile || path.parent != directory) return@mapNotNull null
                Entry(path, attrs.lastModifiedTime().toInstant(), owner)
            }.sortedByDescending { it.modified }
        }
    }

    /** Reserve one slot before rotation. Skip logs owned by another live process. */
    fun maintain(reserve: Int = 0, now: Instant = Instant.now()): Boolean {
        val cutoff = now.minus(RETENTION_DAYS, ChronoUnit.DAYS)
        unsaved.removeAll { it.time < cutoff }
        val logs = entries()
        var count = logs.size
        for ((index, entry) in logs.withIndex()) {
            if (index < MAX_FILES - reserve && entry.modified >= cutoff) continue
            if (entry.path == active && entry.modified >= cutoff) continue
            if (entry.owner != pid && ProcessHandle.of(entry.owner).isPresent) continue
            try {
                if (!Files.isRegularFile(entry.path, NOFOLLOW_LINKS)) continue
                Files.deleteIfExists(entry.path)
                count--
                if (entry.path == active) active = null
            } catch (failure: Exception) {
                System.err.println("AMLL: 旧日志清理失败 ${failure.javaClass.simpleName}")
            }
        }
        return count + reserve <= MAX_FILES
    }

    fun append(record: String, now: Instant = Instant.now()) {
        val bytes = record.toByteArray()
        if (now >= retryAfter) {
            try {
                val path = active
                // Low-volume sessions also rotate so recent writes cannot keep old records indefinitely.
                if (path == null || now >= rotateAt || size + bytes.size > MAX_BYTES) {
                    active = null
                    Files.createDirectories(directory)
                    check(Files.isDirectory(directory, NOFOLLOW_LINKS) && maintain(reserve = 1, now = now))
                    val next = directory.resolve("amll-$pid-${UUID.randomUUID()}.log")
                    Files.write(next, bytes, CREATE_NEW)
                    active = next
                    rotateAt = now.plus(1, ChronoUnit.DAYS)
                    size = bytes.size
                } else {
                    Files.write(path, bytes, APPEND, NOFOLLOW_LINKS)
                    size += bytes.size
                }
                return
            } catch (failure: Exception) {
                active = null
                retryAfter = now.plusSeconds(60)
                System.err.println("AMLL: 日志写入失败，暂存最近记录 ${failure.javaClass.simpleName}")
            }
        }
        if (unsaved.size == 128) unsaved.removeFirst()
        unsaved.addLast(Pending(now, bytes))
    }

    fun export(): Path {
        val cutoff = Instant.now().minus(RETENTION_DAYS, ChronoUnit.DAYS)
        unsaved.removeAll { it.time < cutoff }
        val logs = entries().filter { it.modified >= cutoff }.take(MAX_FILES)
        if (logs.isEmpty() && unsaved.isEmpty()) throw NoLogsException()
        val exports = Files.createDirectories(root.resolve("exports"))
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))
        val target = exports.resolve("AMLL-logs-$stamp-${UUID.randomUUID().toString().take(6)}.zip")
        val partial = Files.createTempFile(exports, "amll-", ".part")
        try {
            writeArchive(partial, logs)
            return Files.move(partial, target)
        } catch (failure: Exception) {
            runCatching { Files.deleteIfExists(partial) }.onFailure { failure.addSuppressed(it) }
            throw failure
        }
    }

    private fun writeArchive(partial: Path, logs: List<Entry>) {
        ZipOutputStream(Files.newOutputStream(partial, NOFOLLOW_LINKS).buffered()).use { zip ->
            for (entry in logs.asReversed()) {
                Files.newInputStream(entry.path, NOFOLLOW_LINKS).use { input ->
                    zip.putNextEntry(ZipEntry(entry.path.fileName.toString()).apply { time = entry.modified.toEpochMilli() })
                    zip.write(input.readNBytes(MAX_BYTES))
                    zip.closeEntry()
                }
            }
            if (unsaved.isNotEmpty()) {
                zip.putNextEntry(ZipEntry("unsaved.log"))
                unsaved.forEach { zip.write(it.bytes) }
                zip.closeEntry()
            }
        }
    }

    companion object {
        const val MAX_FILES = 8
        const val MAX_BYTES = 2 * 1024 * 1024
        private const val RETENTION_DAYS = 7L
        private val NAME = Regex("""amll-([1-9]\d*)-[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}\.log""")

        fun defaultRoot(): Path {
            val home = Path.of(System.getProperty("user.home"))
            val base = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true))
                System.getenv("LOCALAPPDATA")?.takeIf(String::isNotBlank)?.let(Path::of) ?: home.resolve("AppData/Local")
            else System.getenv("XDG_STATE_HOME")?.takeIf(String::isNotBlank)?.let(Path::of) ?: home.resolve(".local/state")
            return base.resolve("amll-into-spw")
        }
    }
}

internal class NoLogsException : Exception()
