package io.github.gaboron.amllspw.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
private fun menuInk() = if (LocalPlayerGlassDark.current) Color.White else Color(0xff202020)

@Composable
private fun SettingTitle(title: String, detail: String) {
    val ink = menuInk()
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).padding(top = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicText(title, Modifier.weight(1f), style = TextStyle(ink, 14.sp, FontWeight.SemiBold))
        BasicText(detail, style = TextStyle(ink.copy(alpha = .65f), 12.sp))
    }
}

@Composable
private fun <T> Choice(title: String, selected: T, choices: List<T>, active: Boolean,
    label: (T) -> String, detail: String = label(selected), change: (T) -> Unit) {
    val index = choices.indexOf(selected)
    val segments = choices.mapIndexed { i, value ->
        val text = label(value)
        PlayerSegment(text, "$title $text", if (value is OriginalSize) 11 + i else 12,
            (value as? LyricFontWeight)?.fontWeight ?: FontWeight.Medium)
    }
    Column(Modifier.padding(horizontal = 8.dp)) {
        SettingTitle(title, detail)
        AnimatedPlayerSwitch(segments, index, menuInk(), Modifier.fillMaxWidth(), active,
            LocalPlayerGlassReducedMotion.current) { change(choices[it]) }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, active: Boolean, update: (Boolean) -> Unit) {
    PlayerGlassMenuItem(active, { update(!checked) }) { PlayerGlassMenuText(label, checked = checked) }
}

@Composable
private fun Options(visible: Boolean, content: @Composable ColumnScope.(Boolean) -> Unit) {
    val duration = if (LocalPlayerGlassReducedMotion.current) 0 else 260
    AnimatedVisibility(visible, enter = expandVertically(tween(duration), Alignment.Top) + fadeIn(tween(duration)),
        exit = shrinkVertically(tween(duration), Alignment.Top) + fadeOut(tween(duration / 2))) {
        Column { content(visible) }
    }
}

@Composable
internal fun OriginalLyricOptions(settings: OriginalSettings, active: Boolean, change: (OriginalSettings) -> Unit) {
    with(settings) {
        Choice("歌词大小", size, OriginalSize.entries, active, OriginalSize::label) { change(copy(size = it)) }
        Choice("字体", font, OriginalFont.entries, active, OriginalFont::label) { change(copy(font = it)) }
        Choice("字重", weight, LyricFontWeight.entries, active, LyricFontWeight::value) { change(copy(weight = it)) }
        Choice("字距", spacing, OriginalSpacing.entries.sortedBy { it.em }, active, OriginalSpacing::label) {
            change(copy(spacing = it))
        }
        Choice("渐变宽度", fadeWidth, listOf(0f, .25f, .5f, .75f, 1f), active, Float::toString, "$fadeWidth em") {
            change(copy(fadeWidth = it))
        }
        PlayerGlassMenuDivider()
        Toggle("模糊", blur, active) { change(copy(blur = it)) }
        Toggle("缩放", scale, active) { change(copy(scale = it)) }
        Toggle("弹簧滚动", spring, active) { change(copy(spring = it)) }
        Toggle("隐藏已唱歌词", hidePassed, active) { change(copy(hidePassed = it)) }
    }
}

@Composable
internal fun OriginalBackgroundOptions(settings: OriginalSettings, active: Boolean, change: (OriginalSettings) -> Unit) {
    fun update(next: OriginalEffects) = change(settings.copy(effects = next))
    val background = settings.background
    Choice("背景", background, OriginalBackground.entries, active, OriginalBackground::label) {
        change(settings.copy(background = it))
    }
    with(settings.effects) {
        Options(background != OriginalBackground.SOLID) { shown ->
            val enabled = active && shown
            Toggle("静态背景", settings.staticBackground, enabled) { change(settings.copy(staticBackground = it)) }
            Options(!settings.staticBackground) {
                Choice("背景帧率", frameRate, listOf(15, 30, 60), enabled && it, Int::toString, "$frameRate FPS") {
                    update(copy(frameRate = it))
                }
            }
            Choice("渲染分辨率", scale, listOf(.25f, .5f, .75f, 1f), enabled, { "${(it * 100).toInt()}%" }) {
                update(copy(scale = it))
            }
        }
        Options(background == OriginalBackground.ISOLATION) {
            PlayerGlassMenuDivider()
            Toggle("光波", lightWave, active && it) { update(copy(lightWave = it)) }
            Toggle("抖动", isolationDither, active && it) { update(copy(isolationDither = it)) }
        }
        Options(background == OriginalBackground.TITANIUM) { shown ->
            val enabled = active && shown
            PlayerGlassMenuDivider()
            Percentage("细颗粒", grain, enabled) { update(copy(grain = it)) }
            Percentage("金属闪粉", sparkle, enabled) { update(copy(sparkle = it)) }
            Percentage("高光", sheen, enabled) { update(copy(sheen = it)) }
            Percentage("金属化", metalness, enabled) { update(copy(metalness = it)) }
            Choice("换曲过渡", crestShiftMs, listOf(0, 500, 1000, 1500, 2000), enabled, Int::toString,
                "$crestShiftMs ms") { update(copy(crestShiftMs = it)) }
            Toggle("抖动", titaniumDither, enabled) { update(copy(titaniumDither = it)) }
        }
    }
}

@Composable
private fun Percentage(title: String, value: Int, active: Boolean, change: (Int) -> Unit) {
    var preview by remember { mutableStateOf<Float?>(null) }
    val level = value / 100f
    val displayed = preview ?: level
    CompositionLocalProvider(LocalPlayerColor provides menuInk()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
            SettingTitle(title, "${(displayed * 100).roundToInt()}%")
            PlayerSlider(level, active, title, LocalPlayerGlassReducedMotion.current,
                cancelOnSecondaryPress = true, displayedValue = displayed, showBubble = false, onPreview = { preview = it },
                onCommit = { fraction, _ -> change((fraction * 100).roundToInt()) })
        }
    }
}

@Composable
internal fun OriginalControlOptions(settings: OriginalSettings, active: Boolean, change: (OriginalSettings) -> Unit) {
    with(settings) {
        Choice("竖屏封面", cover, OriginalCover.entries, active, OriginalCover::label) { change(copy(cover = it)) }
        Choice("控制区", controls, OriginalControls.entries, active, OriginalControls::label) { change(copy(controls = it)) }
        Options(controls == OriginalControls.SPECTRUM) {
            Choice("频谱范围", frequencyRange, OriginalFrequencyRange.entries.sortedBy { it.high },
                active && it, OriginalFrequencyRange::label) { change(copy(frequencyRange = it)) }
            Toggle("镜像频谱", mirrorSpectrum, active && it) { change(copy(mirrorSpectrum = it)) }
        }
        PlayerGlassMenuDivider()
        Toggle("显示歌名", showTitle, active) { change(copy(showTitle = it)) }
        Toggle("显示歌手", showArtist, active) { change(copy(showArtist = it)) }
        Toggle("显示专辑", showAlbum, active) { change(copy(showAlbum = it)) }
        Toggle("显示音量条", showVolume, active) { change(copy(showVolume = it)) }
        Toggle("显示底部按钮", showButtons, active) { change(copy(showButtons = it)) }
    }
}
