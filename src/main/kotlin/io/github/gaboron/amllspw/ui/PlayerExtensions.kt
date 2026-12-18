package io.github.gaboron.amllspw.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.loadSvgPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.gaboron.amllspw.interop.PlayerExtensionClient
import io.github.gaboron.amllspw.interop.PlayerExtensionClient.Control
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.roundToInt

private const val TransitionMs = 180

@Composable
internal fun PlayerExtensionButtons(client: PlayerExtensionClient, side: Float,
    context: PlayerExtensionClient.Context, reducedMotion: Boolean) {
    val host = LocalPlayerGlassPopups.current ?: return
    var panels by remember(client) { mutableStateOf(emptyList<PlayerExtensionClient.Panel>()) }
    VisiblePlayerEffect(client) {
        while (true) {
            panels = withContext(Dispatchers.IO) { client.panels() }
            delay(400)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (panel in panels) key(panel.endpoint) {
            PlayerExtensionButton(client, panel, host, side, context, reducedMotion)
        }
    }
}

@Composable
private fun PlayerExtensionButton(client: PlayerExtensionClient, panel: PlayerExtensionClient.Panel,
    host: PlayerGlassPopups, side: Float, context: PlayerExtensionClient.Context, reducedMotion: Boolean) {
    val entry = remember(panel, host) {
        lateinit var popup: PlayerGlassPopupEntry
        popup = PlayerGlassPopupEntry(panel.label) { popup.expanded = false }
        popup.hasSubmenus = true
        popup
    }
    val currentContext by rememberUpdatedState(context)
    val motionReduced by rememberUpdatedState(reducedMotion)
    val iconSize = side * .60f
    val color = LocalPlayerColor.current
    SideEffect {
        entry.width = panel.width.dp
        entry.keepOnTrackChange = panel.keepOnTrackChange
        entry.source = { ExtensionIcon(panel.svg, null, Modifier.size(iconSize.dp)) }
        entry.sourceColor = color
    }
    DisposableEffect(entry) { onDispose { entry.dismiss() } }

    Box(Modifier.playerGlassAnchor(entry)
        .graphicsLayer { alpha = if (entry.sourceHidden) 0f else 1f }) {
        PlayerMediaButtonContent(panel.label, side, iconSize, true, reducedMotion, icon = { modifier, alpha ->
            ExtensionIcon(panel.svg, panel.label, modifier, alpha)
        }) {
            val session = UUID.randomUUID().toString()
            entry.content = { ExtensionPanel(client, panel, session, currentContext, motionReduced, entry.dismiss) }
            entry.expanded = true
            host.show(entry)
        }
    }
}

@Composable
@Suppress("DEPRECATION")
private fun ExtensionIcon(svg: String, label: String?, modifier: Modifier, alpha: Float = 1f) {
    val density = LocalDensity.current
    val painter = remember(svg, density) {
        svg.takeIf { it.isNotBlank() && it.length <= 65_536 }?.let { source ->
            runCatching {
                source.replace("currentColor", "#ffffff").byteInputStream().use { loadSvgPainter(it, density) }
            }.getOrNull()
        }
    }
    if (painter == null) PlayerIcon("icon_more", label, modifier, alpha)
    else Image(painter, label, modifier, colorFilter = ColorFilter.tint(LocalPlayerColor.current), alpha = alpha)
}

@Composable
private fun ExtensionPanel(client: PlayerExtensionClient, panel: PlayerExtensionClient.Panel, session: String,
    context: PlayerExtensionClient.Context, reducedMotion: Boolean, dismiss: () -> Unit) {
    val state = remember(client, panel, session, context) { ExtensionPanelState(client, panel, session, context) }
    val visibleState by rememberUpdatedState(state.takeIf { LocalPlayerVisible.current })
    val onDismiss by rememberUpdatedState(dismiss)
    LaunchedEffect(client, panel, session) {
        try {
            // Join the old track's in-flight call before touching the provider for the next one.
            snapshotFlow { visibleState }.collectLatest { current ->
                current?.runPanel()
                if (current != null && current === visibleState) onDismiss()
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { client.close(panel, session) }
        }
    }
    if (state.pages.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(60.dp), contentAlignment = Alignment.Center) {
            PlayerGlassMenuText("加载中…")
        }
        return
    }
    val color = if (LocalPlayerGlassDark.current) Color.White else Color(0xff202020)
    CompositionLocalProvider(LocalPlayerColor provides color) {
        PlayerGlassSubmenus(state.pages, onReturnTo = state::back) { controls, level, layer ->
            key(context, controls.firstOrNull()?.text("scrollKey")) {
                ExtensionPageContent(controls, color, reducedMotion, level, layer, state::send)
            }
        }
    }
}

@Composable
internal fun ExtensionPageContent(controls: List<Control>, color: Color, reducedMotion: Boolean,
    level: GlassMenuLevel, layer: GlassMenuLayerState, send: (String, Int, GlassMenuTrigger?) -> Unit) {
    val actions = ExtensionPageActions(level, layer, send)
    Box(Modifier.graphicsLayer { alpha = GlassSubmenuMotion.items(layer.unfoldProgress()) }) {
        PlayerGlassMenu(layer.active) { ExtensionControls(controls, color, reducedMotion, actions) }
    }
}

/** The caller owns the queue and page stack on the UI thread. Only one provider call runs at a time. */
internal class ExtensionPanelState(private val client: PlayerExtensionClient, private val panel: PlayerExtensionClient.Panel,
    private val session: String, private val context: PlayerExtensionClient.Context) {
    private data class Command(val action: String, val value: Int, val trigger: GlassMenuTrigger?, val depth: Int? = null)
    private val commands = ArrayDeque<Command>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    var pages by mutableStateOf(emptyList<GlassMenuPage<List<Control>>>())
        private set

    fun send(action: String, value: Int, trigger: GlassMenuTrigger?) {
        // Only sliders send without a trigger. Keep the final drag value, preserving button ordering.
        val last = commands.lastOrNull()
        if (trigger == null && last?.action == action && last.trigger == null) commands.removeLast()
        commands.addLast(Command(action, value, trigger))
        wake.trySend(Unit)
    }

    fun back(depth: Int) {
        commands.addLast(Command("", 0, null, depth))
        wake.trySend(Unit)
    }

    private suspend fun refresh(command: Command? = null): Boolean {
        val updated = withContext(Dispatchers.IO) {
            if (command != null) client.action(panel, session, context, command.action, command.value)
            client.render(panel, session, context)
        } ?: return false
        val key = extensionPageKey(updated)
        val previous = pages.indexOfLast { it.key == key }
        pages = if (previous < 0) pages + GlassMenuPage(key, updated, command?.trigger)
            else pages.take(previous) + pages[previous].copy(data = updated)
        return true
    }

    suspend fun runPanel() {
        if (!refresh()) return
        while (true) {
            if (commands.isEmpty() && withTimeoutOrNull(160) { wake.receive() } == null) {
                if (!refresh()) return
            }
            val command = commands.removeFirstOrNull() ?: continue
            if (command.depth == null) {
                if (!refresh(command)) return
            } else {
                while (pages.lastIndex > command.depth) {
                    val before = pages.size
                    val action = extensionBackAction(pages.last().data) ?: break
                    if (!refresh(Command(action, 0, null))) return
                    if (pages.size >= before) break
                }
            }
        }
    }
}

private data class ExtensionPageActions(val level: GlassMenuLevel, val state: GlassMenuLayerState,
    val send: (String, Int, GlassMenuTrigger?) -> Unit)

private class ExtensionControlPosition(var coordinates: LayoutCoordinates? = null)

internal fun extensionBackAction(controls: List<Control>): String? {
    for (control in controls) {
        if (control.type == "button" && control.flag("enabled", true)) {
            val action = control.text("action")
            if (action == "back" || action == "backFromCache") return action
        }
        extensionBackAction(control.children)?.let { return it }
    }
    return null
}

private val numberedScrollKey = Regex("(.+[-_])([0-9]+)")

internal fun extensionPageKey(controls: List<Control>): List<String> {
    val first = controls.firstOrNull() ?: return emptyList()
    val page = first.text("pageKey")
    if (page.isNotBlank()) return listOf("page", page)
    val scroll = first.text("scrollKey")
    val series = numberedScrollKey.matchEntire(scroll)?.groupValues?.get(1)
    return if (series == null) listOf("scroll", scroll) else listOf("series", first.type, first.id, series)
}

@Composable
private fun ExtensionControls(controls: List<Control>, color: Color, reducedMotion: Boolean, actions: ExtensionPageActions,
    parent: List<String> = emptyList()) {
    for (control in controls) key(control.id) {
        ExtensionControl(control, color, reducedMotion, Modifier, actions, parent + control.id)
    }
}

@Composable
private fun ExtensionControl(control: Control, color: Color, reducedMotion: Boolean, modifier: Modifier,
    actions: ExtensionPageActions, path: List<String>) {
    val label = control.text("text")
    val action = control.text("action")
    val enabled = control.flag("enabled", true) && action.isNotBlank()
    val interactive = actions.state.active && enabled
    val sizing = control.number("width").takeIf { it > 0 }?.let { modifier.width(it.dp) } ?: modifier
    val padding = control.number("padding").coerceIn(0, 32).dp
    val gap = control.number("gap", 5).coerceIn(0, 24).dp
    when (control.type) {
        "column" -> {
            val bounds = if (control.flag("animateSize") && !reducedMotion) sizing.animateContentSize(tween(260)) else sizing
            Column(bounds.fillMaxWidth().padding(padding), verticalArrangement = Arrangement.spacedBy(gap)) {
                ExtensionControls(control.children, color, reducedMotion, actions, path)
            }
        }
        "row" -> {
            val row = sizing.fillMaxWidth().padding(horizontal = padding)
            val selected = control.selectedSegment()
            if (selected != null) {
                ExtensionSwitch(control, selected, color, reducedMotion, row, actions, path)
            } else Row(row, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (child in control.children) key(child.id) {
                    val weight = if (child.flag("fill")) Modifier.weight(1f) else Modifier
                    ExtensionControl(child, color, reducedMotion, weight, actions, path + child.id)
                }
            }
        }
        "wrap" -> FlowRow(sizing.padding(horizontal = padding), horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            ExtensionControls(control.children, color, reducedMotion, actions, path)
        }
        "text" -> ExtensionText(label, color, control.number("size", 13).coerceIn(10, 24),
            sizing.padding(horizontal = padding), control.flag("emphasis"), control.flag("muted"),
            control.number("lines", 1).coerceIn(1, 5))
        "divider" -> PlayerGlassMenuDivider()
        "button" -> {
            val position = remember { ExtensionControlPosition() }
            val selected = control.flag("selected")
            val click = { actions.send(action, 0, actions.level.trigger(position.coordinates, path)) }
            val svg = control.text("svg")
            Box(Modifier.onGloballyPositioned { position.coordinates = it }
                .graphicsLayer { alpha = actions.state.openerOpacity(path) }) {
                when {
                    svg.isNotBlank() -> PlayerMediaButtonContent(label, 32f, 18f, interactive, reducedMotion, icon = { icon, _ ->
                        ExtensionIcon(svg, label, icon, if (enabled) 1f else .25f)
                    }, onClick = click)
                    control.text("style") == "chip" -> ExtensionChip(label, selected, enabled, interactive, color, reducedMotion, click)
                    else -> PlayerGlassMenuItem(enabled = interactive, onClick = click) { PlayerGlassMenuText(label, enabled) }
                }
            }
        }
        "slider" -> ExtensionSlider(control, sizing, color, interactive, reducedMotion) { id, value ->
            actions.send(id, value, null)
        }
        "progress" -> {
            val value = ((control.properties["value"] as? Number)?.toFloat() ?: 0f)
                .takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
            val displayed by animateFloatAsState(value, if (reducedMotion) snap() else tween(TransitionMs))
            Box(sizing.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(color.copy(alpha = .13f))) {
                Box(Modifier.fillMaxWidth(displayed).height(3.dp).background(color.copy(alpha = .75f)))
            }
        }
    }
}

// Older hosts and malformed groups keep the same buttons and actions in an ordinary row.
private fun Control.selectedSegment(): Int? {
    if (text("style") != "segmented" || children.size !in 2..7) return null
    if (children.any { it.type != "button" || it.text("text").isBlank() || it.text("svg").isNotBlank() }) return null
    return children.indices.singleOrNull { children[it].flag("selected") }
}

@Composable
private fun ExtensionSwitch(control: Control, selected: Int, color: Color, reducedMotion: Boolean,
    modifier: Modifier, actions: ExtensionPageActions, path: List<String>) {
    val title = control.text("text")
    val position = remember { ExtensionControlPosition() }
    val segments = control.children.map { child ->
        val text = child.text("text")
        PlayerSegment(text, if (title.isBlank()) text else "$title $text",
            enabled = child.flag("enabled", true) && child.text("action").isNotBlank())
    }
    Column(modifier.onGloballyPositioned { position.coordinates = it }
        .graphicsLayer { alpha = actions.state.openerOpacity(path) }) {
        if (title.isNotBlank()) PlayerSettingTitle(title, segments[selected].text, color)
        AnimatedPlayerSwitch(segments, selected, color, Modifier.fillMaxWidth(), actions.state.active, reducedMotion) { index ->
            actions.send(control.children[index].text("action"), 0, actions.level.trigger(position.coordinates, path))
        }
    }
}

@Composable
private fun ExtensionChip(label: String, active: Boolean, enabled: Boolean, interactive: Boolean, color: Color, reducedMotion: Boolean,
    onClick: () -> Unit) {
    val tint by animateFloatAsState(if (active) 1f else 0f, if (reducedMotion) snap() else tween(TransitionMs))
    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = .06f + .12f * tint))
        .selectable(active, enabled = interactive, role = Role.Button, onClick = onClick)
        .padding(horizontal = 7.dp, vertical = 5.dp)) {
        ExtensionText(label, color.copy(alpha = if (enabled) .72f + .28f * tint else .42f), 12)
    }
}

@Composable
private fun ExtensionText(text: String, color: Color, size: Int, modifier: Modifier = Modifier, emphasis: Boolean = false,
    muted: Boolean = false, lines: Int = 1) {
    BasicText(text, modifier, style = TextStyle(color = if (muted) color.copy(alpha = .68f) else color, fontSize = size.sp,
        fontWeight = if (emphasis) FontWeight.SemiBold else FontWeight.Normal),
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun ExtensionSlider(control: Control, modifier: Modifier, color: Color, enabled: Boolean, reducedMotion: Boolean,
    onAction: (String, Int) -> Unit) {
    val min = control.number("min")
    val max = control.number("max", 100)
    if (max <= min) return
    val value = control.number("value").coerceIn(min, max)
    val span = max.toDouble() - min
    val level = ((value.toDouble() - min) / span).toFloat()
    val unit = control.text("unit")
    var preview by remember { mutableStateOf<Float?>(null) }
    val animated by animateFloatAsState(level, if (reducedMotion || preview != null) snap() else tween(TransitionMs))
    val displayed = preview ?: if (reducedMotion) level else animated
    val format = { fraction: Float -> (min + span * fraction).roundToInt().toString() + unit }
    val send = { fraction: Float ->
        val next = (min + span * fraction).roundToInt().coerceIn(min, max)
        if (next != value) onAction(control.text("action"), next)
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        PlayerSlider(level, enabled, control.text("text"), reducedMotion, Modifier.weight(1f), formatValue = format,
            displayedValue = displayed, onPreview = { draft ->
                preview = draft
                if (draft != null && control.flag("continuous")) send(draft)
            }, onCommit = { fraction, _ -> send(fraction) })
        val width = control.number("valueWidth")
        if (width > 0) ExtensionText(format(displayed), color, 12, Modifier.width(width.dp), muted = true)
    }
}
