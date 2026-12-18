package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.*
import io.github.gaboron.amllspw.interop.PlayerExtensionClient
import io.github.gaboron.amllspw.interop.RebuiltPlayerBridge
import io.github.gaboron.amllspw.ui.ExtensionPageContent
import io.github.gaboron.amllspw.ui.ExtensionPanelState
import io.github.gaboron.amllspw.ui.GlassMenuLayerState
import io.github.gaboron.amllspw.ui.GlassMenuLevel
import io.github.gaboron.amllspw.ui.extensionBackAction
import io.github.gaboron.amllspw.ui.extensionPageKey
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import javax.management.MBeanServerFactory
import javax.management.ObjectName
import javax.management.StandardMBean

internal fun verifyPlayerExtensions() {
    val server = MBeanServerFactory.newMBeanServer()
    val client = PlayerExtensionClient(server)
    val firstName = ObjectName("io.github.gaboron.amllspw:type=PlayerPanel,version=1,provider=fixture.notes")
    val secondName = ObjectName("io.github.gaboron.amllspw:type=PlayerPanel,version=1,provider=fixture.bookmarks")
    val first = PanelFixture("Notes", 25)
    val second = PanelFixture("Bookmarks", -1)
    server.registerMBean(StandardMBean(first, PanelFixtureMBean::class.java), firstName)
    server.registerMBean(StandardMBean(second, PanelFixtureMBean::class.java), secondName)
    val context = PlayerExtensionClient.Context("song-2", "C:/music/song-2.flac")
    val panels = client.panels()
    check(panels.map { it.label } == listOf("Bookmarks", "Notes"))
    val panel = panels.last()
    val controls = checkNotNull(client.render(panel, "one", context))
    val group = controls.single()
    check(group.type == "column" && group.children.single().text("text") == "Notes: song-2")
    client.action(panel, "one", context, "bookmark", 17)
    check(first.events.single() == listOf("one", context.values(), "bookmark", 17) && second.events.isEmpty())
    client.close(panel, "one")
    check(first.closed == listOf("one"))
    verifySlowPanel(client, panel, context, first)
    verifySegmentedPanel(client, panel, context, first)
    server.unregisterMBean(firstName)
    check(client.render(panel, "one", context) == null && client.panels().single().endpoint == secondName)

    val inactive = ObjectName("io.github.gaboron.amllspw:type=SpectrumSource,version=1,provider=fixture.a")
    val active = ObjectName("io.github.gaboron.amllspw:type=SpectrumSource,version=1,provider=fixture.b")
    server.registerMBean(StandardMBean(SpectrumFixtureMBean { _, _ -> null }, SpectrumFixtureMBean::class.java), inactive)
    server.registerMBean(StandardMBean(SpectrumFixtureMBean { path, position ->
        if (path == context.path && position == 300L) arrayOf(48000, floatArrayOf(), floatArrayOf()) else null
    }, SpectrumFixtureMBean::class.java), active)
    check(client.spectrum(context.path, 300)?.let { it.sampleRate == 48000 && it.magnitudes.isEmpty() } == true)
    check(client.spectrum(context.path, 301) == null)
    server.unregisterMBean(active)
    check(client.spectrum(context.path, 300) == null)

    var enabled = false
    val host = ObjectName("io.github.gaboron.amllspw:type=RebuiltPlayer,version=2")
    RebuiltPlayerBridge({ enabled }, server).use {
        check(server.getAttribute(host, "PanelApiVersion") == 1 && server.getAttribute(host, "SpectrumApiVersion") == 1)
        check(server.getAttribute(host, "Active") == false)
        enabled = true
        check(server.getAttribute(host, "Active") == true)
    }
    check(!server.isRegistered(host))
    verifyExtensionPageIdentity()
    fun button(action: String, enabled: Boolean = true) = PlayerExtensionClient.Control("button", action,
        mapOf("action" to action, "enabled" to enabled), emptyList())
    val disabled = listOf(button("back", false), button("deleteAll"))
    check(extensionBackAction(disabled) == null)
    val row = PlayerExtensionClient.Control("row", "heading", emptyMap<String, String>(),
        disabled + button("backFromCache"))
    check(extensionBackAction(listOf(row)) == "backFromCache")
    println("Player extensions: independent panels, segmented controls, animated sizing, actions and discovery passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifySegmentedPanel(client: PlayerExtensionClient, panel: PlayerExtensionClient.Panel,
    context: PlayerExtensionClient.Context, provider: PanelFixture) {
    fun renderControls() = checkNotNull(client.render(panel, "segments", context))
    val controls = mutableStateOf(renderControls())
    val reduced = mutableStateOf(false)
    val level = GlassMenuLevel()
    val layer = GlassMenuLayerState(true, true, { 1f }, null, { 0f })
    val scene = ImageComposeScene(width = 320, height = 220) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.onGloballyPositioned { level.coordinates = it }) {
                ExtensionPageContent(controls.value, Color.White, reduced.value, level, layer) { action, value, trigger ->
                    check(trigger?.id == listOf("settings", "order"))
                    client.action(panel, "segments", context, action, value)
                    controls.value = renderControls()
                }
            }
        }
    }
    var time = 0L
    fun frame(): Int {
        scene.render(time.also { time += 40_000_000L }).close()
        return checkNotNull(level.coordinates).size.height
    }
    fun tabs() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        .filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab }
    fun click(index: Int) {
        val point = tabs()[index].boundsInWindow.center
        scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isPrimaryPressed = true),
            button = PointerButton.Primary, timeMillis = time / 1_000_000)
        frame()
        scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(),
            button = PointerButton.Primary, timeMillis = time / 1_000_000)
        frame()
    }
    try {
        val before = frame()
        check(tabs().size == 3 && tabs()[0].config[SemanticsProperties.Selected])
        val events = provider.events.size
        click(0)
        click(1)
        check(provider.events.size == events)
        click(2)
        check(provider.events.drop(events).single() == listOf("segments", context.values(), "order-2", 0))
        val heights = List(10) { frame() }
        check(tabs()[2].config[SemanticsProperties.Selected] && heights.any { it in (before + 1) until heights.last() }) {
            "No animated extension size change: $before -> $heights"
        }
        reduced.value = true
        frame()
        click(0)
        check(frame() == before && tabs()[0].config[SemanticsProperties.Selected])
        provider.orderSelection = -1
        controls.value = renderControls()
        frame()
        check(tabs().isEmpty()) { "Rows without one selection should fall back to their buttons" }
    } finally { scene.close() }
}

private fun verifyExtensionPageIdentity() {
    fun key(scroll: String, page: String = "", id: String = "heading", type: String = "column") =
        extensionPageKey(listOf(PlayerExtensionClient.Control(type, id,
            mapOf("scrollKey" to scroll, "pageKey" to page), emptyList())))

    check(key("mixer") != key("settings") && key("settings") != key("cache-0"))
    check(key("cache-0") == key("cache-1"))
    check(key("cache-0") != key("cache-0", id = "details"))
    check(key("context-a", "cache") == key("context-b", "cache"))
    check(key("unchanged", "mixer") != key("unchanged", "settings"))
}

interface PanelFixtureMBean {
    fun getDescriptor(): Map<String, Any>
    fun render(session: String, context: Map<String, String>): List<Map<String, Any>>
    fun action(session: String, context: Map<String, String>, action: String, value: Int)
    fun close(session: String)
}

fun interface SpectrumFixtureMBean {
    fun spectrum(path: String, positionMs: Long): Array<Any>?
}

private class PanelFixture(private val label: String, private val order: Int) : PanelFixtureMBean {
    var orderSelection = 0
    @Volatile var beforeCall: () -> Unit = {}
    val events = mutableListOf<List<Any>>()
    val closed = mutableListOf<String>()

    override fun getDescriptor(): Map<String, Any> = mapOf("label" to label, "order" to order, "width" to 320)

    override fun render(session: String, context: Map<String, String>): List<Map<String, Any>> {
        if (session == "segments") {
            val row = mapOf("type" to "row", "id" to "order", "style" to "segmented", "text" to "顺序",
                "children" to List(3) { i ->
                    mapOf("type" to "button", "id" to "option-$i", "style" to "chip", "text" to "选项$i",
                        "action" to "order-$i", "enabled" to (i != 1), "selected" to (orderSelection == i))
                })
            val rows = if (orderSelection != 2) listOf(row) else listOf(row,
                mapOf("type" to "text", "id" to "detail", "text" to "附加设置"))
            return listOf(mapOf("type" to "column", "id" to "settings", "animateSize" to true, "children" to rows))
        }
        beforeCall()
        return listOf(mapOf("type" to "column", "id" to "summary", "children" to listOf(
            mapOf("type" to "text", "id" to "song", "text" to "$label: ${context["trackId"]}"),
            mapOf("id" to "invalid")
        )))
    }

    override fun action(session: String, context: Map<String, String>, action: String, value: Int) {
        beforeCall()
        if (session == "segments") orderSelection = action.removePrefix("order-").toInt()
        events.add(listOf(session, context, action, value))
    }

    override fun close(session: String) { closed.add(session) }
}

private fun verifySlowPanel(client: PlayerExtensionClient, panel: PlayerExtensionClient.Panel,
    context: PlayerExtensionClient.Context, provider: PanelFixture) = runBlocking {
    val ui = Thread.currentThread()
    val calls = java.util.concurrent.atomic.AtomicInteger()
    val onUi = java.util.concurrent.atomic.AtomicBoolean()
    provider.beforeCall = {
        if (Thread.currentThread() === ui) onUi.set(true)
        calls.incrementAndGet()
        Thread.sleep(40)
    }
    val state = ExtensionPanelState(client, panel, "slow", context)
    val job = launch { state.runPanel() }
    try {
        withTimeout(3000) {
            while (state.pages.isEmpty()) delay(5)
            repeat(20) { state.send("volume", it, null) }
            while (calls.get() < 4) delay(5) // initial render, action, action result and timer
        }
        check(!onUi.get() && provider.events.drop(1).single().last() == 19)
    } finally {
        job.cancelAndJoin()
        provider.beforeCall = {}
    }
}
