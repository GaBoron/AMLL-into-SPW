@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)
package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import io.github.gaboron.amllspw.ui.LyricFontWeight
import io.github.gaboron.amllspw.ui.LyricTypography
import io.github.gaboron.amllspw.ui.OriginalSettings
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.PlayerStage
import io.github.gaboron.amllspw.ui.forSession
import io.github.gaboron.amllspw.lyrics.JapaneseRubyMode
import io.github.gaboron.amllspw.lyrics.TranslationSelection
import io.github.gaboron.amllspw.ui.CustomLyricFontLoader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.function.Consumer

internal class AmllPreferences(private val manager: ConfigManager) : AutoCloseable {
    private val fontSettings = LyricFontSettings(manager)
    private val mutable = MutableStateFlow(decode(manager.getConfig(FILE)))
    val options = mutable.asStateFlow()
    private val mutableOriginalPlayer = MutableStateFlow(isOriginalStage(manager.getConfig(FILE)))
    val originalPlayer = mutableOriginalPlayer.asStateFlow()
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
    @Volatile var onOriginalChange: (() -> Unit)? = null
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
    fun setJapaneseRubyMode(mode: JapaneseRubyMode) =
        saveString(JAPANESE_RUBY_MODE, mode.key, JapaneseRubyMode.DEFAULT.key)
    fun setFooterVisible(visible: Boolean) = saveBoolean("hide_footer", !visible, false)
    fun setRebuildPlayerPage(enabled: Boolean) = saveBoolean("rebuild_player_page", enabled, false)
    fun setImmersivePlayer(enabled: Boolean) = saveBoolean("immersive_player", enabled, false)
    fun setQueueActualOrder(actual: Boolean) = saveBoolean(QUEUE_ACTUAL_ORDER, actual, false)
    fun setPlayerStage(value: String) = saveString(PLAYER_STAGE, value, PlayerStage.DEFAULT.key)

    private fun saveBoolean(key: String, value: Boolean, default: Boolean) = saveValue { config ->
        val previous = config.get(key, default)
        config.set(key, value)
        return@saveValue { config.set(key, previous) }
    }

    private fun saveString(key: String, value: String, default: String) = saveValue { config ->
        val previous = config.get(key, default)
        config.set(key, value)
        return@saveValue { config.set(key, previous) }
    }

    private fun saveValue(update: (ConfigHelper) -> () -> Unit) = synchronized(gate) {
        check(!closed) { "插件已停用" }
        val config = manager.getConfig(FILE)
        check(config.reload()) { "歌词设置读取失败" }
        val restore = update(config)
        try {
            check(config.save()) { "歌词设置保存失败" }
        } catch (failure: Exception) {
            restore()
            throw failure
        }
        // Publish immediately; the file watcher also keeps changes from the host settings in sync.
        refresh(config)
    }

    private fun refresh(config: ConfigHelper) {
        val isOriginal = isOriginalStage(config)
        val next = decode(config)
        val previous: RenderOptions
        val originalChanged: Boolean
        synchronized(gate) {
            if (closed) return
            configureLog(config)
            AmllLog.debug {
                "配置刷新 rebuild=${next.rebuildPlayerPage} immersive=${next.immersiveCover} animated=${next.animatedCover} " +
                    "lowPerformance=${next.reducedMotion} blur=${next.blur} spring=${next.spring} " +
                    "lyricTransition=${next.lyricTransitionMotion} bgMotion=${next.backgroundMotion} " +
                    "coverMotion=${next.coverMotion} uiMotion=${next.playerUiMotion} " +
                    "popupMotion=${next.popupMotion} glassBlur=${next.glassBlur}"
            }
            mutableQueueActualOrder.value = config.get(QUEUE_ACTUAL_ORDER, false)
            originalChanged = mutableOriginalPlayer.value != isOriginal
            mutableOriginalPlayer.value = isOriginal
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
        if (originalChanged) onOriginalChange?.invoke()
        if (previous.japaneseRubyMode != next.japaneseRubyMode ||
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
        onOriginalChange = null
        closePluginResources(AutoCloseable { manager.removeConfigChangeListener(listener) }, AutoCloseable(::closeFontLoader))
    }

    private fun closeFontLoader() {
        try {
            fontWorker.execute { fontLoader.close() }
        } finally {
            fontWorker.shutdown()
        }
    }
    private fun decode(c: ConfigHelper): RenderOptions {
        val romanization = c.get("romanization", true)
        val rawJapaneseRubyMode = c.get(JAPANESE_RUBY_MODE, "")
        val japaneseRubyMode = if (rawJapaneseRubyMode.isNotBlank()) {
            JapaneseRubyMode.fromPreference(rawJapaneseRubyMode)
        } else {
            JapaneseRubyMode.migrate(
                automaticJapaneseRuby = c.get("automatic_japanese_ruby", false),
                automaticFurigana = c.get("automatic_furigana", false),
                romanization = romanization,
            )
        }
        return RenderOptions(
        blur = c.get("blur", true), scale = c.get("scale", true), glow = c.get("glow", true),
        spring = c.get("spring", true), hidePassed = c.get("hide_passed", false),
        hideFooter = c.get("hide_footer", false),
        hidePoetry = c.get("hide_poetry", false),
        translation = c.get("translation", true),
        romanizationFirst = c.get("romanization_first", false),
        translationLanguage = c.get("translation_language", TranslationSelection.DEFAULT_LANGUAGE),
        romanization = romanization, reducedMotion = c.get("reduced_motion", false),
        lyricTransitionMotion = c.get("lyric_transition_motion", true),
        backgroundMotion = c.get("background_motion", true),
        coverMotion = c.get("cover_motion", true),
        playerUiMotion = c.get("player_ui_motion", true),
        popupMotion = c.get("popup_motion", true),
        glassBlur = c.get("glass_blur", true),
        japaneseRubyMode = japaneseRubyMode,
        automaticCantoneseRuby = c.get("automatic_cantonese_ruby", false),
        automaticKoreanRuby = c.get("automatic_korean_ruby", false),
        automaticVocalRoles = c.get("automatic_vocal_roles", false),
        rebuildPlayerPage = c.get("rebuild_player_page", false),
        immersivePlayer = c.get("immersive_player", false),
        centerCoverWithoutLyrics = c.get("center_cover_without_lyrics", false),
        immersiveCover = c.get("immersive_cover", false),
        animatedCover = c.get("animated_cover", false),
        enhancedFlow = c.get("enhanced_flow", false),
        flowMouseDisturbance = c.get("flow_mouse_disturbance", false),
        flowBassDisturbance = c.get("flow_bass_disturbance", false),
        advancedShading = c.get("advanced_shading", false),
        frostedFill = c.get("frosted_fill", false),
        coloredLyrics = c.get("colored_lyrics", false),
        dynamicVolume = c.get("dynamic_loudness", false),
        rainbowLyrics = c.get("rainbow_lyrics", false),
        orbitLyrics = c.get("orbit_lyrics", false),
        hdrLyrics = c.get("hdr_lyrics", true),
        brightHdrLyrics = c.get("bright_hdr_lyrics", false),
        typography = LyricTypography.fromPreferences(c.get("font_weight", LyricFontWeight.DEFAULT.value), c.get("font_size", "auto")),
    ).withStage(PlayerStage.fromPreference(c.get(PLAYER_STAGE, PlayerStage.DEFAULT.key)))
        .withBadApple(c.get("bad_apple", false))
    }

    private fun isOriginalStage(config: ConfigHelper) =
        config.get(PLAYER_STAGE, PlayerStage.DEFAULT.key) == PlayerStage.ORIGINAL_KEY

    companion object {
        fun configureLog(config: ConfigHelper) = AmllLog.configure(config.get("log_level", "normal"))
        internal const val FILE = "amll.json"
        internal const val JAPANESE_RUBY_MODE = "japanese_ruby_mode"
        internal const val PLAYER_STAGE = "player_stage"
        private const val QUEUE_ACTUAL_ORDER = "queue_actual_order"
    }
}
