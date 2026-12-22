package io.github.gaboron.amllspw.telemetry

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.*
import java.awt.Dimension
import java.awt.KeyboardFocusManager
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.KeyStroke

object PrivacySettings {
    @JvmStatic fun show() {
        val running = Telemetry.service
        if (running != null) return running.show()
        // SPW can invoke a settings button even when the plugin is stopped.
        kotlin.concurrent.thread(isDaemon = true, name = "amll-privacy") {
            runCatching {
                val store = TelemetryStore(io.github.gaboron.amllspw.diagnostics.DiagnosticFiles.defaultRoot().resolve("telemetry"))
                val enabled = store.decision() == true
                val policy = readPolicy()
                java.awt.EventQueue.invokeLater {
                    runCatching {
                        PrivacyDialog { choice ->
                            Telemetry.service?.let { it.decide(choice) } ?: kotlin.concurrent.thread(isDaemon = true) {
                                runCatching {
                                    if (choice && store.decision() != true) store.purge()
                                    store.decide(choice)
                                    if (!choice) store.purge()
                                }
                            }
                        }.show(enabled, policy)
                    }
                }
            }
        }
    }

    internal fun readPolicy(): List<String> = checkNotNull(
        PrivacySettings::class.java.getResourceAsStream("/amll/privacy.md")
    ).bufferedReader().use { it.readText() }.replace("\r\n","\n").trim().split("\n\n")
}

internal class PrivacyDialog(private val decide: (Boolean) -> Unit) {
    private var window: JDialog? = null

    fun close() {
        window?.dispose()
        window = null
    }

    fun show(enabled: Boolean, policy: List<String>) {
        window?.takeIf { it.isShowing }?.let { it.toFront(); return }
        val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
        val dialog = JDialog(owner, "AMLL into SPW · 隐私条款与匿名遥测")
        window = dialog
        dialog.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        dialog.minimumSize = Dimension(440,360)
        dialog.preferredSize = Dimension(570,560)
        dialog.rootPane.registerKeyboardAction({ dialog.dispose() }, KeyStroke.getKeyStroke("ESCAPE"),
            JComponent.WHEN_IN_FOCUSED_WINDOW)
        fun choose(value: Boolean) {
            if (window !== dialog || !dialog.isShowing) return
            decide(value)
            close()
        }
        dialog.contentPane = ComposePanel().apply {
            setContent {
                SaltTheme(configs = SaltConfigs.default(isDarkTheme = false)) {
                    val colors = SaltTheme.colors
                    Column(Modifier.fillMaxSize().background(colors.background).padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(text = "匿名遥测 · " + if (enabled) "已开启" else "已关闭",
                            style = SaltTheme.textStyles.largeTitle, color = colors.text)
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(text = "开启匿名遥测可帮助改进性能和兼容性。拒绝不影响任何功能，关闭窗口或按 Esc 会保留当前选择。",
                                color = colors.text)
                            for (paragraph in policy) {
                                if (paragraph.startsWith("#")) {
                                    Text(text = paragraph.trimStart('#', ' '), color = colors.text,
                                        style = SaltTheme.textStyles.main.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
                                } else Text(text = paragraph, color = colors.text)
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { choose(false) }, text = if (enabled) "关闭并清除数据" else "拒绝",
                                appearance = ButtonAppearance.Subtle, size = ControlSize.Regular)
                            Button(onClick = { choose(true) }, text = if (enabled) "保持开启" else "开启匿名遥测",
                                appearance = ButtonAppearance.Filled, size = ControlSize.Regular)
                        }
                    }
                }
            }
        }
        dialog.pack()
        dialog.setLocationRelativeTo(owner)
        dialog.isVisible = true
    }

}
