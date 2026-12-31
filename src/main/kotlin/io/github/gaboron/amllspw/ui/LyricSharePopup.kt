package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.gaboron.amllspw.lyrics.LyricLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private object WindowCenter : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize) = IntOffset((windowSize.width - popupContentSize.width) / 2,
            (windowSize.height - popupContentSize.height) / 2)
}

@Composable
internal fun LyricSharePopup(song: LyricsPresentation, language: String, dismiss: () -> Unit,
    copyText: suspend (String) -> Unit, copyImage: suspend (ImageBitmap) -> Unit) {
    val window = LocalWindowInfo.current.containerSize
    val size = with(LocalDensity.current) { window.toSize().toDpSize() }
    Popup(WindowCenter, onDismissRequest = dismiss, properties = PopupProperties(focusable = true)) {
        Box(Modifier.size(size).badAppleOutput().background(Color.Black.copy(alpha = .54f))
            .onPreviewKeyEvent {
                if (it.key != Key.Escape) false else {
                    if (it.type == KeyEventType.KeyUp) dismiss()
                    true
                }
            }.padding(12.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.matchParentSize().pointerInput(dismiss) { detectTapGestures { dismiss() } })
            LyricSharePanel(song, language, dismiss, copyText, copyImage)
        }
    }
}

@Composable
private fun LyricSharePanel(song: LyricsPresentation, language: String, dismiss: () -> Unit,
    copyText: suspend (String) -> Unit, copyImage: suspend (ImageBitmap) -> Unit) {
    val indices = remember(song.document) { song.document.lines.indices.filter { song.document.lines[it].text.isNotBlank() } }
    val lines = remember(indices, song.document) { indices.map(song.document.lines::get) }
    val translations = remember(song.document, language) {
        val display = song.document.displayLines(language)
        indices.map { display[it].translation }
    }
    val translated = remember(translations) { translations.any { it.isNotBlank() } }
    var selected by remember(lines) { mutableStateOf(emptySet<Int>()) }
    var anchor by remember(lines) { mutableStateOf<Int?>(null) }
    var modifiers by remember { mutableStateOf(PointerKeyboardModifiers()) }
    fun select(index: Int) {
        val start = anchor
        if (modifiers.isShiftPressed && start != null) {
            val range = minOf(start, index)..maxOf(start, index)
            selected = if (modifiers.isCtrlPressed) selected + range else range.toSet()
        } else {
            selected = if (index in selected) selected - index else selected + index
            anchor = index
        }
    }
    var translate by remember(lines) { mutableStateOf(false) }
    var template by remember { mutableStateOf(ShareTemplate.CLASSIC) }
    var preview by remember { mutableStateOf(false) }
    val rowIds = remember(selected) { selected.sorted() }
    val selection = remember(song.document, rowIds) {
        song.document.copy(lines = rowIds.map(lines::get))
    }
    val locales = LocalLocaleList.current
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var copying by remember { mutableStateOf(false) }
    var notice by remember(selection, translate, template) { mutableStateOf("") }

    // Keep the last preview on screen, but only allow copying the current request.
    var displayed by remember(song.trackKey, song.document, selected.isEmpty()) {
        mutableStateOf<ShareCard?>(null)
    }
    var card by remember(rowIds, translate, song, language, locales, template) {
        mutableStateOf<Result<ShareCard>?>(null)
    }
    LaunchedEffect(rowIds, translate, song, language, locales, template) {
        if (selected.isEmpty()) return@LaunchedEffect
        delay(16)
        card = try {
            Result.success(withContext(Dispatchers.Default) {
                layoutShareCard(song, selection, translate, language, locales, template, rowIds)
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AmllLog.error("歌词分享图片生成失败", failure)
            Result.failure(failure)
        }
        displayed = card?.getOrNull()
    }
    fun copy(label: String, action: suspend () -> Unit) {
        copying = true
        scope.launch {
            notice = try {
                action()
                "${label}已复制"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AmllLog.error("歌词分享复制失败", failure)
                failure.message ?: "复制失败，请重试"
            } finally {
                copying = false
            }
        }
    }

    BoxWithConstraints(Modifier.sizeIn(maxWidth = 964.dp, maxHeight = 680.dp).fillMaxSize()
        .clip(RoundedCornerShape(24.dp)).background(Color(0xff202024))
        // Keep taps in empty panel space from reaching the scrim behind it.
        .pointerInput(Unit) { awaitCancellation() }
        .onPreviewKeyEvent {
            if (!copying && it.isCtrlPressed && it.key == Key.A) {
                if (it.type == KeyEventType.KeyDown) {
                    anchor = null
                    selected = lines.indices.toSet()
                }
                true
            } else false
        }
        .padding(16.dp)) {
        val wide = maxWidth >= 660.dp
        val showList = wide || !preview
        val readyCard = card?.getOrNull()
        val issue = card?.exceptionOrNull()?.let { it.message ?: "图片生成失败，请重试" }
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("歌词分享", Modifier.weight(1f), size = 20, bold = true)
                if (!wide) Action(if (preview) "选词" else "预览") { preview = !preview }
                Spacer(Modifier.width(8.dp))
                Action("完成", enabled = !copying, click = dismiss)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (showList) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val all = selected.size == lines.size
                            Action(if (all) "取消全选" else "全选", enabled = !copying) {
                                anchor = null
                                selected = if (all) emptySet() else lines.indices.toSet()
                            }
                            Spacer(Modifier.weight(1f))
                            if (translated) {
                                Row(Modifier.toggleable(translate, !copying, Role.Checkbox) { translate = it }
                                    .padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    CheckMark(translate)
                                    Label("包含翻译", Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Box(Modifier.weight(1f)) {
                            LazyColumn(Modifier.fillMaxSize().padding(end = 10.dp)
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            if (event.type == PointerEventType.Press) modifiers = event.keyboardModifiers
                                            if (event.type == PointerEventType.Release) {
                                                awaitPointerEvent(PointerEventPass.Final)
                                                modifiers = PointerKeyboardModifiers()
                                            }
                                        }
                                    }
                                }, state = scroll,
                                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                itemsIndexed(lines) { index, line ->
                                    ShareRow(line, index in selected, translations[index], translate, !copying) {
                                        select(index)
                                    }
                                }
                            }
                            VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                        }
                    }
                }
                if (wide || preview) {
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = .22f)).padding(12.dp), contentAlignment = Alignment.Center) {
                        AnimatedContent(displayed, contentKey = { it != null }, contentAlignment = Alignment.Center,
                            transitionSpec = { (fadeIn(tween(180)) togetherWith fadeOut(tween(120))).using(null) },
                            label = "share preview visibility") { visibleCard ->
                            if (visibleCard == null) {
                                Label(issue ?: "勾选歌词后预览图片", color = Color.LightGray)
                            } else {
                                SharePreview(visibleCard)
                            }
                        }
                    }
                    TemplatePicker(song, template, !copying) { template = it }
                }
            }
            Spacer(Modifier.height(12.dp))
            Label(when {
                copying -> "正在复制…"
                notice.isNotEmpty() -> notice
                issue != null -> issue
                else -> "已选 ${selected.size} / ${lines.size} 行"
            }, color = Color.LightGray, size = 13)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action("复制文本", Modifier.weight(1f), enabled = !copying && selected.isNotEmpty()) {
                    copy("文本") { copyText(selection.plainText(translate, language)) }
                }
                Action("复制歌词图片", Modifier.weight(1f), enabled = !copying && readyCard != null, primary = true) {
                    if (readyCard != null) copy("图片") {
                        copyImage(withContext(Dispatchers.Default) { readyCard.bitmap() })
                    }
                }
            }
        }
    }
}

@Composable
private fun TemplatePicker(song: LyricsPresentation, selected: ShareTemplate, enabled: Boolean,
    select: (ShareTemplate) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    BoxWithConstraints {
        val edge = (maxHeight / ShareTemplate.entries.size - 23.dp).coerceIn(44.dp, 58.dp)
        var itemHeight by remember { mutableIntStateOf(0) }
        val position by animateFloatAsState(selected.ordinal.toFloat(), tween(260))
        Box(Modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (template in ShareTemplate.entries) {
                    val active = selected == template
                    Column(Modifier.onSizeChanged { itemHeight = it.height }.clip(shape)
                        .selectable(active, enabled, Role.RadioButton) { select(template) },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Canvas(Modifier.size(edge)
                            .padding(4.dp).clip(RoundedCornerShape(10.dp))) {
                            val ratio = size.width / CARD_WIDTH
                            withTransform({
                                scale(ratio, ratio, Offset.Zero)
                                inset(0f, 0f, size.width - CARD_WIDTH, size.height - CARD_WIDTH)
                            }) {
                                drawShareThumbnail(template, song)
                            }
                        }
                        Label(template.label, size = 12, bold = active,
                            color = if (active) Color.White else Color.LightGray)
                    }
                }
            }
            Box(Modifier.align(Alignment.TopCenter).offset {
                IntOffset(0, ((itemHeight + 8.dp.roundToPx()) * position).toInt())
            }.size(edge).border(2.dp, Color.White, shape))
        }
    }
}

@Composable
private fun ShareRow(line: LyricLine, checked: Boolean, translation: String, translate: Boolean,
    enabled: Boolean, change: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(Color.White.copy(alpha = if (checked) .12f else 0f))
        .toggleable(checked, enabled, Role.Checkbox) { change() }.padding(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        CheckMark(checked)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            val align = if (line.duet) TextAlign.Right else TextAlign.Left
            Label(line.text, Modifier.fillMaxWidth(), size = if (line.background) 14 else 17,
                bold = !line.background, align = align)
            if (translation.isNotBlank()) {
                AnimatedVisibility(translate,
                    enter = expandVertically(tween(180), expandFrom = Alignment.Top) + fadeIn(tween(120, 120)),
                    exit = fadeOut(tween(90)) + shrinkVertically(tween(170, 60), shrinkTowards = Alignment.Top)) {
                    Label(translation, Modifier.fillMaxWidth(), color = Color.LightGray, align = align)
                }
            }
        }
    }
}

@Composable
private fun CheckMark(checked: Boolean) {
    Canvas(Modifier.size(19.dp).clip(RoundedCornerShape(6.dp))
        .background(if (checked) Color.White else Color.Transparent)
        .border(1.5.dp, Color.White.copy(alpha = .5f), RoundedCornerShape(6.dp))) {
        if (checked) {
            val middle = Offset(size.width * .42f, size.height * .68f)
            drawLine(Color.Black, Offset(size.width * .23f, size.height * .49f), middle, 2.dp.toPx(), StrokeCap.Round)
            drawLine(Color.Black, middle, Offset(size.width * .77f, size.height * .31f), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun Action(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, primary: Boolean = false,
    click: () -> Unit) {
    val fill = if (primary) Color.White else Color(0xff39393e)
    val emphasis by animateFloatAsState(if (enabled) 1f else 0f, tween(150))
    Box(modifier.clip(RoundedCornerShape(50)).background(fill.copy(alpha = .34f + .66f * emphasis))
        .clickable(enabled = enabled, role = Role.Button, onClick = click).padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) {
        val color = if (primary) Color.Black else Color.White
        Label(text, color = color.copy(alpha = .5f + .5f * emphasis), bold = true)
    }
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier, size: Int = 14, color: Color = Color.White,
    bold: Boolean = false, align: TextAlign = TextAlign.Start) {
    BasicText(text, modifier, style = TextStyle(color = color, fontSize = size.sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal, textAlign = align))
}
