package io.github.gaboron.amllspw.diagnostics

import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal val AmllLog = DiagnosticLog()

internal enum class LogLevel { NORMAL, DETAILED, DEBUG }

/** Shared by plugin callbacks and static settings actions, which also work while disabled. */
internal class DiagnosticLog(private val files: DiagnosticFiles = DiagnosticFiles(DiagnosticFiles.defaultRoot())) {
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "amll-diagnostics").apply { isDaemon = true }
    }.apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(2, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }
    private val pending = AtomicInteger()
    private val dropped = AtomicInteger()
    private var cleanup: ScheduledFuture<*>? = null
    private val lastFailure = mutableMapOf<String, Long>()
    @Volatile private var level = LogLevel.NORMAL

    @Synchronized
    fun start(plugin: String, host: String) {
        cleanup?.cancel(false)
        cleanup = worker.scheduleWithFixedDelay({
            runCatching { files.maintain() }.onFailure {
                System.err.println("AMLL: 日志清理失败 ${it.javaClass.simpleName}")
            }
        }, 0, 1, TimeUnit.HOURS)
        lastFailure.clear()
        info("开始启动 AMLL=$plugin SPW=$host OS=${System.getProperty("os.name")} " +
            "arch=${System.getProperty("os.arch")} Java=${Runtime.version()}")
    }

    @Synchronized
    fun stop() {
        info("日志会话结束")
        cleanup?.cancel(false)
        cleanup = null
        level = LogLevel.NORMAL
    }

    fun configure(value: String) {
        val next = LogLevel.entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: LogLevel.NORMAL
        if (level == next) return
        level = next
        info("日志级别 $next")
    }

    // Only pass fixed event names, counts, flags and enums. Never include media identifiers or raw input.
    fun info(message: String) = submit("INFO", message)
    fun detail(message: () -> String) {
        if (level >= LogLevel.DETAILED) submit("DETAIL", message())
    }
    fun debug(message: () -> String) {
        if (level == LogLevel.DEBUG) submit("DEBUG", message())
    }

    fun warn(event: String, cause: Throwable) = failure("WARN", event, cause)
    fun error(event: String, cause: Throwable) = failure("ERROR", event, cause)

    @Synchronized
    private fun failure(severity: String, event: String, cause: Throwable) {
        // A failing host poll or repeated redraw must not flood the log or console.
        val key = "$event ${cause.javaClass.name}"
        val now = System.nanoTime()
        val last = lastFailure[key]
        if (last != null && now - last < TimeUnit.SECONDS.toNanos(10)) return
        lastFailure[key] = now
        System.err.println("AMLL: $key")
        submit(severity, event, cause)
    }

    private fun submit(severity: String, message: String, failure: Throwable? = null) {
        // Leave room for failures during bursts. Export and maintenance never compete for these slots.
        if (pending.incrementAndGet() > (if (failure == null) 448 else 512)) {
            pending.decrementAndGet()
            dropped.incrementAndGet()
            return
        }
        val time = Instant.now()
        val thread = Thread.currentThread().threadId()
        val depth = when (level) {
            LogLevel.NORMAL -> 6
            LogLevel.DETAILED -> 16
            LogLevel.DEBUG -> 48
        }
        worker.execute {
            try {
                files.append(buildString {
                    val skipped = dropped.getAndSet(0)
                    if (skipped > 0) appendLine("$time WARN 日志队列繁忙，跳过 $skipped 条")
                    appendLine("$time [$thread] $severity $message")
                    if (failure != null) appendFailure(failure, depth)
                }.take(16_384))
            } finally {
                pending.decrementAndGet()
            }
        }
    }

    // Exception messages and file names can include lyrics, local paths, URLs or access tokens.
    private fun StringBuilder.appendFailure(error: Throwable, depth: Int) {
        var cause: Throwable? = error
        repeat(5) {
            val current = cause ?: return
            appendLine("  ${current.javaClass.name}")
            for (frame in current.stackTrace.take(depth)) {
                appendLine("    at ${frame.className}.${frame.methodName}:${frame.lineNumber}")
            }
            current.suppressed.take(4).forEach { appendLine("    suppressed ${it.javaClass.name}") }
            cause = current.cause
        }
    }

    /** FIFO order includes failures submitted immediately before the user presses Export. */
    fun export(): Future<Path> = worker.submit<Path> { files.export() }
}
