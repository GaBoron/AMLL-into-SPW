package io.github.gaboron.amllspw.diagnostics

import java.nio.file.Path
import java.time.Instant

internal val AmllLog = DiagnosticLog()
internal enum class LogLevel { NORMAL, DETAILED, DEBUG }

/** Only the JVM can safely inspect host exceptions. Never forward exception messages,
 * file names or local paths to the native diagnostic queue. */
internal class DiagnosticLog(private val files: DiagnosticFiles = DiagnosticFiles(DiagnosticFiles.defaultRoot())) {
    @Volatile private var level = LogLevel.NORMAL

    fun start(plugin: String, host: String) {
        files.maintain()
        info("开始启动 AMLL=$plugin SPW=$host OS=${System.getProperty("os.name")} " +
            "arch=${System.getProperty("os.arch")} Java=${Runtime.version()}")
    }
    fun stop() {
        info("日志会话结束")
        files.close()
        level = LogLevel.NORMAL
    }
    fun configure(value: String) {
        val next = LogLevel.entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: LogLevel.NORMAL
        if (level == next) return
        level = next
        info("日志级别 $next")
    }
    fun info(message: String) = submit("INFO", message)
    fun detail(message: () -> String) {
        if (level >= LogLevel.DETAILED) submit("DETAIL", message())
    }
    fun debug(message: () -> String) {
        if (level == LogLevel.DEBUG) submit("DEBUG", message())
    }
    fun warn(event: String, cause: Throwable) = submit("WARN", event, cause)
    fun error(event: String, cause: Throwable) = submit("ERROR", event, cause)

    private fun submit(severity: String, message: String, failure: Throwable? = null) {
        val time = Instant.now()
        val depth = when (level) {
            LogLevel.NORMAL -> 6
            LogLevel.DETAILED -> 16
            LogLevel.DEBUG -> 48
        }
        val key = if (failure == null) "" else "$message ${failure.javaClass.name}"
        val record = buildString {
            appendLine("$time [${Thread.currentThread().threadId()}] $severity $message")
            var cause = failure
            repeat(5) {
                val current = cause ?: return@buildString
                appendLine("  ${current.javaClass.name}")
                for (frame in current.stackTrace.take(depth)) {
                    appendLine("    at ${frame.className}.${frame.methodName}:${frame.lineNumber}")
                }
                current.suppressed.take(4).forEach { appendLine("    suppressed ${it.javaClass.name}") }
                cause = current.cause
            }
        }
        files.append(record.take(16_384), time, key)
    }
    /** The settings action already invokes export off the UI thread. */
    fun export(): Path = files.export()
}
