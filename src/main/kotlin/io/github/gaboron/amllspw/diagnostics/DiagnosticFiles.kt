package io.github.gaboron.amllspw.diagnostics

import io.github.gaboron.amllspw.core.NativeCore
import io.github.gaboron.amllspw.core.NativeHandle
import java.nio.file.Path
import java.time.Instant

private object NativeLog {
    init { NativeCore.load() }
    external fun create(root: String): Long
    external fun release(id: Long)
    external fun record(id: Long, time: Long, message: String, key: String)
    external fun maintain(id: Long, time: Long)
    external fun export(id: Long): String?
}

internal class DiagnosticFiles(private val root: Path) : AutoCloseable {
    private var session: NativeHandle? = null
    private fun writer() = session ?: NativeHandle(NativeLog.create(root.toAbsolutePath().normalize().toString()),
        NativeLog::release).also { session = it }

    @Synchronized fun append(record: String, now: Instant = Instant.now(), key: String = "") =
        writer().access { NativeLog.record(it, now.toEpochMilli(), record, key) }

    @Synchronized fun maintain(now: Instant = Instant.now()) =
        writer().access { NativeLog.maintain(it, now.toEpochMilli()) }

    fun export(): Path = synchronized(this) { writer() }.access {
        Path.of(NativeLog.export(it) ?: throw NoLogsException())
    }

    @Synchronized override fun close() {
        session?.close()
        session = null
    }

    companion object {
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
