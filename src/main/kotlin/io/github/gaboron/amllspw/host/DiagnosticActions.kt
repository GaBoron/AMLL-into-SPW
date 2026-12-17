package io.github.gaboron.amllspw.host

import com.xuncorp.spw.workshop.api.WorkshopApi
import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.diagnostics.NoLogsException
import java.awt.Desktop
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Invoked by SPW's settings even if startup failed before the playback hooks were installed. */
object DiagnosticActions {
    internal const val HINT = "可在插件配置 → 日志与诊断中导出日志"
    private val exporting = AtomicBoolean()

    @JvmStatic
    fun exportLogs() {
        if (!exporting.compareAndSet(false, true)) return
        thread(name = "amll-export", isDaemon = true) {
            try {
                val path = AmllLog.export().get()
                val shown = runCatching { reveal(path) }.isSuccess
                notify("日志已导出至 ${if (shown) path.fileName else path}", WorkshopApi.Ui.ToastType.Success)
            } catch (error: Exception) {
                val cause = error.cause ?: error
                if (cause is NoLogsException) {
                    notify("暂无可导出的日志，请启用插件后重试", WorkshopApi.Ui.ToastType.Warning)
                } else {
                    AmllLog.error("日志导出失败", cause)
                    notify("日志导出失败，请检查可用磁盘空间和写入权限", WorkshopApi.Ui.ToastType.Error)
                }
            } finally {
                exporting.set(false)
            }
        }
    }

    private fun reveal(path: Path) {
        val desktop = Desktop.getDesktop()
        if (desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR))
            desktop.browseFileDirectory(path.toFile())
        else desktop.open(path.parent.toFile())
    }

    private fun notify(message: String, type: WorkshopApi.Ui.ToastType) {
        runCatching { WorkshopApi.ui.toast(message, type) }
    }
}
