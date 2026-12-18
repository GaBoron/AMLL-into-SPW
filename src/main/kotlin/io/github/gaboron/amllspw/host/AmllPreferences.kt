@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)
package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import io.github.gaboron.amllspw.ui.LyricFontWeight
import io.github.gaboron.amllspw.ui.LyricTypography
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.lyrics.TranslationSelection
import io.github.gaboron.amllspw.spectrum.VolumeMode
import io.github.gaboron.amllspw.ui.CustomLyricFontLoader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.function.Consumer

internal class AmllPreferences(private val manager: ConfigManager) : AutoCloseable {
    private val fontSettings = LyricFontSettings(manager)
    private val volumeSwitches = VolumeSwitches { message ->
        runCatching { WorkshopApi.ui.toast(message, WorkshopApi.Ui.ToastType.Warning) }
    }
    private val mutable = MutableStateFlow(decode(manager.getConfig(FILE)))
    val options = mutable.asStateFlow()
    private val mutableQueueActualOrder = MutableStateFlow(false)
    val queueActualOrder = mutableQueueActualOrder.asStateFlow()
    private val fontLoader = CustomLyricFontLoader()
    private val fontWorker = Executors.newSingleThreadExecutor { task -> Thread(task, "amll-font-loader").apply { isDaemon = true } }
    private val gate = Any()
    private var generation = 0L
    private var closed = false
    private var lastFontFailure: String? = null
    private var requestedFontPath = ""
    @Volatile var onAnnotationChange: (() -> Unit)? = null
    private val listener = Consumer<ConfigHelper> { if (it.reload()) refresh(it) }
    init {
        try {
            manager.addConfigChangeListener(FILE, listener)
            refresh(manager.getConfig(FILE))
        } catch (error: Throwable) {
            synchronized(gate) {
                closed = true
                generation++
            }
            closePluginResources(AutoCloseable { manager.removeConfigChangeListener(listener) },
                AutoCloseable(::closeFontLoader), cause = error)
            throw error
        }
    }

    fun reload() {
        val config = manager.getConfig(FILE)
        if (config.reload()) refresh(config)
    }

    fun setTranslation(visible: Boolean) = saveBoolean("translation", visible, true)
    fun setRomanization(visible: Boolean) = saveBoolean("romanization", visible, true)
    fun setFooterVisible(visible: Boolean) = saveBoolean("hide_footer", !visible, false)
    fun setRebuildPlayerPage(enabled: Boolean) = saveBoolean("rebuild_player_page", enabled, false)
    fun setQueueActualOrder(actual: Boolean) = saveBoolean(QUEUE_ACTUAL_ORDER, actual, false)

    private fun saveBoolean(key: String, value: Boolean, default: Boolean) = synchronized(gate) {
        check(!closed) { "插件已停用" }
        val config = manager.getConfig(FILE)
        check(config.reload()) { "歌词设置读取失败" }
        val previous = config.get(key, default)
        config.set(key, value)
        try {
            check(config.save()) { "歌词设置保存失败" }
        } catch (failure: Exception) {
            config.set(key, previous)
            throw failure
        }
        // Publish immediately; the file watcher also keeps changes from the host settings in sync.
        refresh(config)
    }

    private fun refresh(config: ConfigHelper) {
        val next = decode(config)
        val previous: RenderOptions
        synchronized(gate) {
            if (closed) return
            configureLog(config)
            AmllLog.debug {
                "配置刷新 rebuild=${next.rebuildPlayerPage} immersive=${next.immersiveCover} animated=${next.animatedCover} " +
                    "reducedMotion=${next.reducedMotion} blur=${next.blur} spring=${next.spring}"
            }
            mutableQueueActualOrder.value = config.get(QUEUE_ACTUAL_ORDER, false)
            previous = mutable.value
            val path = try {
                fontSettings.read()
            } catch (failure: Exception) {
                AmllLog.warn("字体设置读取失败，保留当前字体", failure)
                requestedFontPath
            }
            val hadFont = requestedFontPath.isNotBlank()
            requestedFontPath = path
            val request = ++generation
            val pending = next.typography.copy(
                customFont = previous.typography.customFont.takeIf { path.isNotBlank() },
                bundledFamily = previous.typography.bundledFamily.takeIf { previous.typography.weight == next.typography.weight },
            )
            mutable.value = next.copy(typography = pending)
            if (path.isBlank()) lastFontFailure = null
            if (path.isNotBlank() || hadFont || pending.bundledFamily == null) fontWorker.execute {
                if (synchronized(gate) { closed || generation != request }) return@execute
                if (path.isBlank()) fontLoader.clear()
                val loaded = if (path.isNotBlank()) runCatching { fontLoader.load(Path.of(path), pending.weight) } else null
                val custom = loaded?.getOrNull()
                val bundled = pending.bundledFamily ?: if (custom == null) runCatching { pending.weight.family }
                    .onFailure { AmllLog.warn("内置歌词字体加载失败", it) }.getOrNull() else null
                var warning: Throwable? = null
                synchronized(gate) {
                    if (!closed && generation == request) {
                        mutable.value = next.copy(typography = pending.copy(customFont = custom, bundledFamily = bundled))
                        if (loaded?.isSuccess == true) lastFontFailure = null
                        else if (loaded != null && lastFontFailure != path) {
                            lastFontFailure = path
                            warning = loaded.exceptionOrNull()
                        }
                    }
                }
                warning?.let { failure ->
                    val message = "自定义歌词字体无法加载，已使用内置字体"
                    AmllLog.warn(message, failure)
                    runCatching { WorkshopApi.ui.toast("$message。${DiagnosticActions.HINT}", WorkshopApi.Ui.ToastType.Warning) }
                }
            }
        }
        if (previous.automaticJapaneseRuby != next.automaticJapaneseRuby ||
            previous.automaticCantoneseRuby != next.automaticCantoneseRuby ||
            previous.automaticKoreanRuby != next.automaticKoreanRuby ||
            previous.automaticVocalRoles != next.automaticVocalRoles)
            onAnnotationChange?.invoke()
    }

    override fun close() {
        synchronized(gate) {
            if (closed) return
            closed = true
            generation++
        }
        onAnnotationChange = null
        closePluginResources(AutoCloseable { manager.removeConfigChangeListener(listener) }, AutoCloseable(::closeFontLoader))
    }

    private fun closeFontLoader() {
        try {
            fontWorker.execute { fontLoader.close() }
        } finally {
            fontWorker.shutdown()
        }
    }
    private fun decode(c: ConfigHelper) = RenderOptions(
        blur = c.get("blur", true), scale = c.get("scale", true), glow = c.get("glow", true),
        spring = c.get("spring", true), hidePassed = c.get("hide_passed", false),
        hideFooter = c.get("hide_footer", false),
        hidePoetry = c.get("hide_poetry", false),
        translation = c.get("translation", true),
        romanizationFirst = c.get("romanization_first", false),
        translationLanguage = c.get("translation_language", TranslationSelection.DEFAULT_LANGUAGE),
        romanization = c.get("romanization", true), reducedMotion = c.get("reduced_motion", false),
        automaticJapaneseRuby = c.get("automatic_japanese_ruby", false),
        automaticCantoneseRuby = c.get("automatic_cantonese_ruby", false),
        automaticKoreanRuby = c.get("automatic_korean_ruby", false),
        automaticVocalRoles = c.get("automatic_vocal_roles", false),
        rebuildPlayerPage = c.get("rebuild_player_page", false),
        centerCoverWithoutLyrics = c.get("center_cover_without_lyrics", false),
        immersiveCover = c.get("immersive_cover", false),
        animatedCover = c.get("animated_cover", false),
        enhancedFlow = c.get("enhanced_flow", false),
        flowMouseDisturbance = c.get("flow_mouse_disturbance", false),
        flowBassDisturbance = c.get("flow_bass_disturbance", false),
        coloredLyrics = c.get("colored_lyrics", false),
        volumeMode = volumeSwitches.select(c.get("dynamic_volume", false), c.get("loudness_gain", false)),
        rainbowLyrics = c.get("rainbow_lyrics", false),
        orbitLyrics = c.get("orbit_lyrics", false),
        hdrLyrics = c.get("hdr_lyrics", true),
        brightHdrLyrics = c.get("bright_hdr_lyrics", false),
        typography = LyricTypography.fromPreferences(c.get("font_weight", LyricFontWeight.DEFAULT.value), c.get("font_size", "auto")),
    )
    companion object {
        fun configureLog(config: ConfigHelper) = AmllLog.configure(config.get("log_level", "normal"))
        internal const val FILE = "amll.json"
        private const val QUEUE_ACTUAL_ORDER = "queue_actual_order"
    }
}

/** A file watcher may report the same edit more than once. Warn once per conflict. */
internal class VolumeSwitches(private val warn: (String) -> Unit) {
    private var conflict = false

    @Synchronized
    fun select(balance: Boolean, gain: Boolean): VolumeMode? {
        val previous = conflict
        conflict = balance && gain
        if (conflict && !previous) warn("谁让你都开的？")
        return when {
            conflict -> null
            gain -> VolumeMode.GAIN
            balance -> VolumeMode.BALANCE
            else -> null
        }
    }
}
