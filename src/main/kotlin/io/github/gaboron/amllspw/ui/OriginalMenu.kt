package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.*
import androidx.compose.ui.geometry.Offset

private inline fun <reified T : Enum<T>> T.next(): T {
    val values = enumValues<T>()
    return values[(ordinal + 1) % values.size]
}

private enum class Section(val label: String) {
    LYRICS("歌词样式"), BACKGROUND("背景效果"), CONTROLS("封面与控件")
}

/** Same menu for the three-dot button and the whole page, even with lyrics and controls hidden. */
@Composable
internal fun OriginalMenu(settings: OriginalSettings, change: (OriginalSettings?) -> Unit,
    content: @Composable (Modifier, Modifier, () -> Unit) -> Unit) {
    val host = LocalPlayerGlassPopups.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    var button by remember { mutableStateOf(Offset.Zero) }
    var point by remember { mutableStateOf<IntOffset?>(null) }
    val gesture = Modifier.onGloballyPositioned { origin = it.positionInWindow() }
        .lyricContextMenuGesture(Unit) { point = (origin + it).round() }
    val anchor = Modifier.onGloballyPositioned { button = it.positionInWindow() + Offset(0f, it.size.height.toFloat()) }
    content(gesture, anchor) { point = button.round() }
    val location = point ?: return
    if (host == null) return
    val entry = remember { PlayerGlassPopupEntry("原生 AMLL") { point = null }.apply {
        atPointer = true
        width = 304.dp
    } }
    DisposableEffect(entry) { onDispose { entry.expanded = false } }
    var section by remember(entry) { mutableStateOf<Section?>(null) }
    val draw: @Composable () -> Unit = {
        val scroll = key(section) { androidx.compose.foundation.rememberScrollState() }
        PlayerGlassMenu(active = entry.expanded, scroll = scroll) {
            fun apply(value: OriginalSettings?) {
                if (!entry.expanded) return
                if (value == null) entry.dismiss()
                change(value)
            }
            @Composable fun item(label: String, checked: Boolean? = null, action: () -> Unit) {
                PlayerGlassMenuItem(entry.expanded, action) { PlayerGlassMenuText(label, checked = checked) }
            }
            with(settings) {
                if (section != null) {
                    item("‹　返回原生 AMLL") { section = null }
                    PlayerGlassMenuDivider()
                }
                when (section) {
                    null -> {
                        item("退出原生 AMLL") { apply(null) }
                        item("恢复上游默认设置") { apply(OriginalSettings()) }
                        PlayerGlassMenuDivider()
                        item("显示歌词", !hideLyrics) { apply(copy(hideLyrics = !hideLyrics)) }
                        item("显示翻译", translation) { apply(copy(translation = !translation)) }
                        item("显示行级音译", romanization) { apply(copy(romanization = !romanization)) }
                        item("音译排在翻译前", romanizationFirst) { apply(copy(romanizationFirst = !romanizationFirst)) }
                        PlayerGlassMenuDivider()
                        for (page in Section.entries) item(page.label + "　›") { section = page }
                    }
                    Section.LYRICS -> {
                        item("歌词大小　" + size.label) { apply(copy(size = size.next())) }
                        item("字体　" + font.label) { apply(copy(font = font.next())) }
                        item("字重　" + weight.value) { apply(copy(weight = weight.next())) }
                        item("字距　" + spacing.label) { apply(copy(spacing = spacing.next())) }
                        item("渐变宽度　" + fadeWidth + " em") {
                            apply(copy(fadeWidth = if (fadeWidth >= 1f) 0f else fadeWidth + .25f))
                        }
                        item("模糊", blur) { apply(copy(blur = !blur)) }
                        item("缩放", scale) { apply(copy(scale = !scale)) }
                        item("弹簧滚动", spring) { apply(copy(spring = !spring)) }
                        item("隐藏已唱歌词", hidePassed) { apply(copy(hidePassed = !hidePassed)) }
                    }
                    Section.BACKGROUND -> {
                        item("背景　" + background.label) { apply(copy(background = background.next())) }
                        if (background != OriginalBackground.SOLID) with(effects) {
                            fun update(next: OriginalEffects) = apply(settings.copy(effects = next))
                            item("静态背景", staticBackground) { apply(settings.copy(staticBackground = !staticBackground)) }
                            if (!staticBackground) item("背景帧率　$frameRate FPS") {
                                update(copy(frameRate = when (frameRate) { 60 -> 30; 30 -> 15; else -> 60 }))
                            }
                            item("渲染分辨率　" + (scale * 100).toInt() + "%") {
                                update(copy(scale = if (scale <= .25f) 1f else scale - .25f))
                            }
                            if (background == OriginalBackground.ISOLATION) {
                                item("光波", lightWave) { update(copy(lightWave = !lightWave)) }
                                item("抖动", isolationDither) { update(copy(isolationDither = !isolationDither)) }
                            }
                            if (background == OriginalBackground.TITANIUM) {
                                fun Int.advance() = if (this == 100) 0 else (this + 10).coerceAtMost(100)
                                item("细颗粒　$grain%") { update(copy(grain = grain.advance())) }
                                item("金属闪粉　$sparkle%") { update(copy(sparkle = sparkle.advance())) }
                                item("高光　$sheen%") { update(copy(sheen = sheen.advance())) }
                                item("金属化　$metalness%") { update(copy(metalness = metalness.advance())) }
                                item("换曲过渡　$crestShiftMs ms") {
                                    update(copy(crestShiftMs = if (crestShiftMs >= 2000) 0 else crestShiftMs + 500))
                                }
                                item("抖动", titaniumDither) { update(copy(titaniumDither = !titaniumDither)) }
                            }
                        }
                    }
                    Section.CONTROLS -> {
                        item("竖屏封面　" + cover.label) { apply(copy(cover = cover.next())) }
                        item("控制区　" + controls.label) { apply(copy(controls = controls.next())) }
                        if (controls == OriginalControls.SPECTRUM) {
                            item("频谱范围　" + frequencyRange.label) { apply(copy(frequencyRange = frequencyRange.next())) }
                            item("镜像频谱", mirrorSpectrum) { apply(copy(mirrorSpectrum = !mirrorSpectrum)) }
                        }
                        item("显示歌名", showTitle) { apply(copy(showTitle = !showTitle)) }
                        item("显示歌手", showArtist) { apply(copy(showArtist = !showArtist)) }
                        item("显示专辑", showAlbum) { apply(copy(showAlbum = !showAlbum)) }
                        item("显示音量条", showVolume) { apply(copy(showVolume = !showVolume)) }
                        item("显示底部按钮", showButtons) { apply(copy(showButtons = !showButtons)) }
                    }
                }
            }
        }
    }
    SideEffect {
        entry.anchor = IntRect(location, IntSize(1, 1))
        entry.content = draw
        entry.expanded = true
        host.show(entry)
    }
}
