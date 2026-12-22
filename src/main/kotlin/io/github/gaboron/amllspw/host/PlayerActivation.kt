@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)
package io.github.gaboron.amllspw.host

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xuncorp.spw.workshop.api.WorkshopApi
import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.telemetry.Fallback
import io.github.gaboron.amllspw.telemetry.Fault
import io.github.gaboron.amllspw.telemetry.Telemetry

/** Multiple scaffold compositions share a single activation. Never alter the enable route itself. */
internal class PlayerActivation {
    private var pending by mutableStateOf(true)

    @Composable
    fun AfterConfirmation(enabling: Boolean, install: () -> Unit) {
        if (pending && !enabling) LaunchedEffect(this) {
            if (claim()) install()
        }
    }

    @Synchronized private fun claim(): Boolean {
        if (!pending) return false
        pending = false
        return true
    }

    @Synchronized fun close() { pending = false }
}

internal fun reportMountFailure(runtime: AmllRuntime, failure: Throwable) {
    AmllLog.warn("播放页重构入口不可用，保留原版页面", failure)
    if (runtime.preferences.options.value.rebuildPlayerPage) {
        Telemetry.fault(Fault.page_mount_fail, Fallback.page_host)
        runCatching {
            WorkshopApi.ui.toast("播放页面重构未启用，${DiagnosticActions.HINT}", WorkshopApi.Ui.ToastType.Warning)
        }
    }
}
