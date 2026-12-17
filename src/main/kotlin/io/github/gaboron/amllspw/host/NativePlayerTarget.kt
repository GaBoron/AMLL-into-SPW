package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import com.xuncorp.spw.workshop.api.WorkshopApi
import org.objectweb.asm.*
import java.io.File
import java.util.jar.JarFile

/** Replaces the sheet's explicit player call; Workshop skips replacements with nonzero default masks. */
internal data class NativePlayerTarget(
    val page: Member,
    val caller: String,
    val theme: Member,
    val chrome: List<Chrome>,
    val glassEnabled: Member,
    val glassCaller: Member,
    val sheetLocal: Member,
    val sheetExpanded: Member,
    val sheetBottom: Member,
    val sheetProgress: Member,
    val moreMenu: MoreMenu?,
    val pointerSetting: PointerSetting?,
    val windowPlayerMount: WindowPlayerMount,
    val captionThemeCallers: List<Member>,
    val fullscreenCaption: FullscreenCaption?,
) {
    data class Member(val owner: String, val name: String, val descriptor: String) {
        val parameters: List<String> get() = Type.getArgumentTypes(descriptor)
            .takeWhile { it.descriptor != COMPOSER }.map { it.className }
    }
    data class MoreMenu(
        val builder: Member,
        val artistNames: Member?,
        val library: Member,
        val trackFlow: Member,
        val mediaId: Member,
        val playerState: Member,
    )
    data class Chrome(val member: Member, val caller: String)
    data class WindowPlayerMount(val scaffold: Member, val caller: Member)
    data class PointerSetting(val getter: Member, val callers: Set<Member>)
    data class FullscreenCaption(val icon: Member, val caller: Member)
    private data class Call(val target: Member, val opcode: Int, val defaultMask: Int?)
    private data class Body(
        val member: Member,
        val access: Int,
        val markers: List<String>,
        val calls: List<Call>,
        val lambdaTargets: List<Member>,
    )

    val parameters: List<String> get() = page.parameters

    companion object {
        private const val PAGE = "com.xuncorp.voxzen.ui.player.PlayerScreen (PlayerScreen.kt:"
        private const val SHEET_CONTENT = "com.xuncorp.voxzen.ui.main.surface.PlayerSheetContent (MainSurface.kt:"
        private const val SHEET_LAMBDA = "com.xuncorp.voxzen.ui.main.surface.PlayerBottomSheet.<anonymous>.<anonymous> (MainSurface.kt:"
        private const val SHEET_SCAFFOLD = "com.xuncorp.voxzen.ui.main.surface.PlayerBottomSheet (MainSurface.kt:"
        private const val THEME = "com.moriafly.salt.ui.ChangeSaltThemeIsDark (SaltTheme.kt:"
        private const val TITLE_BAR = "com.xuncorp.voxzen.ui.main.titlebar.MainTitleBar (MainTitleBar.kt:"
        private const val WINDOW_CAPTIONS = "com.moriafly.salt.ui.platform.windows.WindowsSaltWindowFrame.<anonymous> (WindowsSaltWindowFrame.kt:"
        private const val FULLSCREEN_CAPTION = "com.xuncorp.voxzen.ui.window.fullscreen.FullscreenButton (FullscreenButton.kt:"
        private const val SURFACE = "com.xuncorp.voxzen.ui.main.surface.MainSurfaceContent (MainSurface.kt:"
        private const val WINDOW = "com.xuncorp.voxzen.ui.main.ComposableSingletons\$MainWindowContentKt."
        private const val GLASS = "com.xuncorp.voxzen.ui.main.surface.PlayerSurfaceGlass (MainSurface.kt:"
        private const val COVER = "com.xuncorp.voxzen.ui.player.FloatPlaybackCover (FloatPlaybackCover.kt:"
        private const val MINI = "com.xuncorp.voxzen.ui.player.mini.MiniPlayer (MiniPlayerContent.kt:"
        private const val COMPOSER = "Landroidx/compose/runtime/Composer;"
        private const val LOCAL = "()Landroidx/compose/runtime/ProvidableCompositionLocal;"
        private const val SHEET_STATE = "com/xuncorp/voxzen/ui/component/PlayerSheetState"
        private const val MORE = "com.xuncorp.voxzen.ui.player.popup.PlayerMoreMenuFlyout (PlayerMoreMenuFlyout.kt:"
        private const val LIBRARY_MENU = "com.xuncorp.voxzen.ui.screen.track.popupmenu.MultipleTrackPopupMenu ("
        private const val TRACK = "Lcom/xuncorp/voxzen/data/entity/Track;"
        private const val NAVIGATOR = "Lcom/xuncorp/voxzen/ui/navigation/Navigator;"
        private const val MENU_SCOPE = "Lcom/moriafly/salt/ui/popup/PopupMenuScope;"
        private val markers = listOf(PAGE, SHEET_CONTENT, SHEET_LAMBDA, SHEET_SCAFFOLD, THEME, SURFACE, WINDOW, GLASS, COVER, MINI, MORE,
            LIBRARY_MENU, TITLE_BAR, WINDOW_CAPTIONS, FULLSCREEN_CAPTION)
        private val autoHidePointer = Member(
            "com/xuncorp/voxzen/util/AppConfig", "getAutoHideMousePointerOnPlaybackScreen", "()Z",
        )
        private val captionThemeFlag =
            Member("com/moriafly/salt/ui/window/SaltWindowProperties", "getCaptionButtonIsDarkTheme", "()Z")

        fun discover(host: File = NativeLyricsTarget.hostArchive(WorkshopApi::class.java)): NativePlayerTarget =
            JarFile(host).use { jar ->
                val bodies = mutableListOf<Body>()
                for (entry in jar.entries()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("Player discovery interrupted")
                    if (!entry.name.endsWith(".class")) continue
                    val bytes = jar.getInputStream(entry).use { it.readBytes() }
                    val pool = String(bytes, Charsets.ISO_8859_1)
                    if (markers.any { it in pool }) bodies += read(bytes)
                }
                val page = bodies.filter { body -> body.markers.any { it.startsWith(PAGE) } }.singleOrNull()
                    ?: error("无法唯一确认播放页面入口")
                val args = Type.getArgumentTypes(page.member.descriptor)
                require(page.access and Opcodes.ACC_STATIC != 0 && Type.getReturnType(page.member.descriptor) == Type.VOID_TYPE &&
                    args.size == 7 && args[0].descriptor == "Lkotlin/jvm/functions/Function0;" &&
                    args[1] == Type.BOOLEAN_TYPE && args[2].sort == Type.OBJECT &&
                    args[3].descriptor == "Landroidx/compose/ui/Modifier;" && args[4].descriptor == COMPOSER &&
                    args[5] == Type.INT_TYPE && args[6] == Type.INT_TYPE) { "播放页面签名已改变" }
                val sites = bodies.filter { body -> body.member.owner != page.member.owner }.flatMap { body ->
                    body.calls.filter { it.target == page.member }.map { body to it }
                }
                require(sites.size == 1) { "播放页面调用不唯一（${sites.size}）" }
                val (caller, call) = sites.single()
                // SPW can place this call in a dedicated composable or directly in the sheet lambda.
                val sheetContent = caller.markers.any { it.startsWith(SHEET_CONTENT) || it.startsWith(SHEET_LAMBDA) }
                require(sheetContent && call.opcode == Opcodes.INVOKESTATIC && call.defaultMask == 0) { "播放页面调用约定已改变" }
                val theme = bodies.singleOrNull { body ->
                    body.markers.any { it.startsWith(THEME) } && body.access and Opcodes.ACC_STATIC != 0 &&
                        body.member.descriptor == "(ZLkotlin/jvm/functions/Function2;${COMPOSER}I)V"
                } ?: error("无法唯一确认播放页面内容容器")
                // Reuse the same Salt theme when replacing the sheet's PlayerScreen call.
                val contentSites = bodies.filter { it.member.owner == page.member.owner }.flatMap { body ->
                    body.calls.filter { it.target == theme.member }.map { body to it }
                }
                require(contentSites.size == 1 && contentSites.single().first.member == page.member &&
                    contentSites.single().second.opcode == Opcodes.INVOKESTATIC) { "播放页面内容调用不唯一" }
                val surface = bodies.marked(SURFACE)
                require(surface.member.owner == caller.member.owner) { "播放页面与主界面不属于同一容器" }
                val glass = bodies.marked(GLASS)
                val glassArgs = Type.getArgumentTypes(glass.member.descriptor)
                require(glass.access and Opcodes.ACC_STATIC != 0 &&
                    Type.getReturnType(glass.member.descriptor) == Type.VOID_TYPE && glassArgs.size == 6 &&
                    glassArgs[0].sort == Type.OBJECT && glassArgs[1] == Type.BOOLEAN_TYPE &&
                    glassArgs[2].sort == Type.OBJECT && glassArgs[3].descriptor == "Lkotlin/jvm/functions/Function2;" &&
                    glassArgs[4].descriptor == COMPOSER && glassArgs[5] == Type.INT_TYPE) { "播放页面玻璃容器签名已改变" }
                val glassSite = bodies.single { body ->
                    body.member.owner == surface.member.owner && body.markers.any { "MainSurfaceContent." in it } &&
                        body.calls.any { it.target == glass.member && it.opcode == Opcodes.INVOKESTATIC }
                }
                // The desktop layout reads its material flag immediately before creating the glass wrapper.
                val glassEnabled = glassSite.calls.takeWhile { it.target != glass.member }.single { call ->
                    call.opcode == Opcodes.INVOKEVIRTUAL && call.target.descriptor == "()Z" &&
                        Type.getArgumentTypes(glassSite.member.descriptor).any {
                            it.descriptor == "L${call.target.owner};"
                        }
                }.target
                val mode = jar.bodies(glassEnabled.owner).single { it.member == glassEnabled }
                require(mode.access and (Opcodes.ACC_STATIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) == 0) {
                    "播放页玻璃开关不是实例方法"
                }

                // The desktop and touch screens both call FloatPlaybackCover. Its own drawing
                // slot has a unique call site and keeps the original modifiers in the host.
                val cover = bodies.marked(COVER)
                require(cover.member.descriptor == "(ZZ${COMPOSER}II)V")
                val coverContent = cover.calls.single { call ->
                    call.opcode == Opcodes.INVOKESTATIC && call.defaultMask == 0 &&
                        call.target.descriptor == "(Lkotlin/jvm/functions/Function0;ZZZLandroidx/compose/ui/Modifier;${COMPOSER}II)V"
                }.target

                val mini = bodies.marked(MINI)
                val miniArgs = Type.getArgumentTypes(mini.member.descriptor)
                require(mini.access and Opcodes.ACC_STATIC != 0 && Type.getReturnType(mini.member.descriptor) == Type.VOID_TYPE &&
                    miniArgs.size == 8 && miniArgs[0].descriptor == "Lkotlin/jvm/functions/Function0;" &&
                    miniArgs[1].descriptor == "Landroidx/compose/ui/Modifier;" && miniArgs[2] == Type.LONG_TYPE &&
                    miniArgs[3].sort == Type.OBJECT && miniArgs[4].sort == Type.OBJECT &&
                    miniArgs[5].descriptor == COMPOSER && miniArgs.drop(6).all { it == Type.INT_TYPE }) {
                    "迷你播放条签名已改变"
                }
                val miniCalls = bodies.filter { it.member.owner == surface.member.owner }
                    .flatMap { it.calls }.filter { it.target == mini.member }
                require(miniCalls.size == 1 && miniCalls.single().opcode == Opcodes.INVOKESTATIC &&
                    miniCalls.single().defaultMask in listOf(0, 16)) { "主界面迷你播放条调用约定已改变" }
                // MiniPlayer also omits a default argument. Suppress its explicit theme/content
                // slot so the capsule background and all controls disappear together.
                val miniContentSites = bodies.filter { it.member.owner == mini.member.owner }.flatMap { body ->
                    body.calls.filter { it.target == theme.member }.map { body to it }
                }
                require(miniContentSites.size == 1 && miniContentSites.single().first.member == mini.member &&
                    miniContentSites.single().second.opcode == Opcodes.INVOKESTATIC) { "迷你播放条内容调用不唯一" }

                val local = page.calls.map { it.target }.distinct().single { candidate ->
                    candidate.descriptor == LOCAL && listOf(surface, mini).all { body ->
                        body.calls.any { it.target == candidate && it.opcode == Opcodes.INVOKESTATIC }
                    }
                }
                val expanded = surface.calls.filter { it.opcode == Opcodes.INVOKEVIRTUAL &&
                    it.target.owner == SHEET_STATE && it.target.descriptor == "()Z" }
                    .map { it.target }.distinct().singleOrNull() ?: error("无法唯一确认播放页展开状态")
                require(mini.calls.any { it.target == expanded && it.opcode == Opcodes.INVOKEVIRTUAL }) { "迷你播放条展开状态已改变" }
                val stateBodies = jar.getInputStream(requireNotNull(jar.getJarEntry("$SHEET_STATE.class"))).use { read(it.readBytes()) }
                val bottom = stateBodies.single { body -> body.access and Opcodes.ACC_PUBLIC != 0 &&
                    Type.getArgumentTypes(body.member.descriptor).isEmpty() &&
                    Type.getReturnType(body.member.descriptor).sort == Type.OBJECT }.member
                val bottomOwner = Type.getReturnType(bottom.descriptor).internalName
                val bottomBodies = jar.getInputStream(requireNotNull(jar.getJarEntry("$bottomOwner.class"))).use { read(it.readBytes()) }
                val progress = bottomBodies.single { it.member.name == "progress" && it.member.descriptor == "()F" }.member
                require(bodies.any { body -> body.member.owner == surface.member.owner &&
                    body.calls.any { it.target == bottom } && body.calls.any { it.target == progress } }) {
                    "播放页滑动进度来源已改变"
                }
                NativePlayerTarget(page.member, caller.member.owner, theme.member, listOf(
                    Chrome(coverContent, cover.member.owner),
                    Chrome(theme.member, mini.member.owner),
                ), glassEnabled, glassSite.member, local, expanded, bottom, progress, moreMenu(jar, bodies),
                    pointerSetting(bodies, surface), windowPlayerMount(bodies, glass, glassSite),
                    captionThemeCallers(bodies, theme.member, local, expanded), fullscreenCaption(bodies))
            }

        private fun captionThemeCallers(bodies: List<Body>, theme: Member, sheetLocal: Member,
            expanded: Member): List<Member> {
            fun find(marker: String, usedByCaption: (Body) -> Boolean): Member? {
                val body = bodies.singleOrNull { candidate -> candidate.markers.any { it.startsWith(marker) } }
                    ?: return null
                if (!usedByCaption(body) ||
                    body.calls.count { it.target == theme && it.opcode == Opcodes.INVOKESTATIC } != 1 ||
                    bodies.filter { it.member.owner == body.member.owner }.sumOf { caller ->
                        caller.calls.count { it.target == theme }
                    } != 1) return null
                return body.member
            }
            // The recorder addresses call sites by class. Each must have one theme call.
            return listOfNotNull(
                find(TITLE_BAR) { body -> body.calls.any { it.target == sheetLocal } && body.calls.any { it.target == expanded } },
                find(WINDOW_CAPTIONS) { body ->
                    body.member.owner == "com/moriafly/salt/ui/platform/windows/WindowsSaltWindowFrameKt" &&
                        body.calls.any { it.target == captionThemeFlag }
                },
            )
        }

        private fun fullscreenCaption(bodies: List<Body>): FullscreenCaption? {
            val button = bodies.singleOrNull { body -> body.markers.any { it.startsWith(FULLSCREEN_CAPTION) } }
                ?: return null
            val icon = button.calls.singleOrNull { call ->
                call.opcode == Opcodes.INVOKESTATIC && call.defaultMask == 0 &&
                    call.target.owner == "com/moriafly/salt/ui/IconKt" &&
                    call.target.descriptor == "(Landroidx/compose/ui/graphics/painter/Painter;Ljava/lang/String;" +
                        "Landroidx/compose/ui/Modifier;J${COMPOSER}II)V"
            } ?: return null
            if (bodies.filter { it.member.owner == button.member.owner }.sumOf { body ->
                    body.calls.count { it.target == icon.target }
                } != 1) return null
            return FullscreenCaption(icon.target, button.member)
        }

        private fun windowPlayerMount(bodies: List<Body>, glass: Body, glassSite: Body): WindowPlayerMount {
            val container = bodies.marked(SHEET_SCAFFOLD)
            fun Body.hasBox() = calls.any { it.target.owner == "androidx/compose/foundation/layout/BoxKt" }
            if (!container.hasBox()) {
                // The extracted sheet and our overlay share the full-window Box in PlayerSurfaceGlass.
                val content = bodies.singleOrNull { body ->
                    body.member in glassSite.lambdaTargets && body.calls.any { call ->
                        call.target == container.member && call.opcode == Opcodes.INVOKESTATIC && call.defaultMask == 0
                    }
                }
                require(content != null && glass.hasBox() && glass.calls.any {
                    it.target.owner == "androidx/compose/foundation/layout/SizeKt" &&
                        it.target.name.startsWith("fillMaxSize")
                }) { "无法确认播放页的窗口容器" }
            }
            val scaffold = container.calls.singleOrNull { call ->
                call.opcode == Opcodes.INVOKESTATIC &&
                    call.target.owner == "com/moriafly/salt/ui/BottomSheetScaffoldKt" &&
                    call.target.name.startsWith("BottomSheetScaffold-") &&
                    call.target.descriptor.endsWith("${COMPOSER}II)V")
            }?.target ?: error("无法确认独立播放页挂载点")
            return WindowPlayerMount(scaffold, container.member)
        }

        private fun pointerSetting(bodies: List<Body>, surface: Body): PointerSetting? {
            fun readsSetting(body: Body) = body.calls.any { it.opcode == Opcodes.INVOKEVIRTUAL && it.target == autoHidePointer }
            val window = bodies.singleOrNull { body ->
                body.markers.any { it.startsWith(WINDOW) } && readsSetting(body)
            } ?: return null
            if (!readsSetting(surface)) return null
            return PointerSetting(autoHidePointer, setOf(surface.member, window.member))
        }

        private fun moreMenu(jar: JarFile, bodies: List<Body>): MoreMenu? = runCatching {
            val flyout = bodies.marked(MORE)
            val media = "Lcom/xuncorp/pisces/PiscesMediaItem;"
            val builderSignature = "($TRACK$media${NAVIGATOR}Ljava/awt/datatransfer/Clipboard;" +
                "Lcom/xuncorp/voxzen/service/PlaybackLyricsContent;Ljava/lang/String;" +
                "Landroidx/compose/runtime/State;$MENU_SCOPE)Lkotlin/Unit;"
            // The builder is an ordinary lambda target. Its original call to Salt UI supplies
            // optional arguments, so Workshop cannot replace the window at that call site.
            val builder = bodies.single { body ->
                body.member.owner == flyout.member.owner && body.member.descriptor == builderSignature &&
                    body.access and Opcodes.ACC_STATIC != 0 &&
                    body.calls.any { it.target.name == "getDesktopLyrics" }
            }.member
            val trackFlow = flyout.calls.single { it.opcode == Opcodes.INVOKEVIRTUAL &&
                it.target.descriptor == "(Ljava/lang/String;)Lkotlinx/coroutines/flow/Flow;" }.target
            val library = flyout.calls.single { it.opcode == Opcodes.INVOKESTATIC &&
                it.target.descriptor == "()L${trackFlow.owner};" }.target
            val mediaId = flyout.calls.single { it.opcode == Opcodes.INVOKEVIRTUAL &&
                it.target.owner == "com/xuncorp/pisces/PiscesMediaItem" &&
                it.target.descriptor == "()Ljava/lang/String;" }.target
            val playerState = flyout.calls.single { it.opcode == Opcodes.INVOKESTATIC &&
                it.target.owner.startsWith("com/xuncorp/pisces/") &&
                it.target.descriptor == "()Lkotlinx/coroutines/flow/StateFlow;" }.target
            MoreMenu(builder, artistNames(jar, bodies), library, trackFlow, mediaId, playerState)
        }.onFailure { AmllLog.warn("播放器更多菜单不可用", it) }.getOrNull()

        private fun artistNames(jar: JarFile, bodies: List<Body>): Member? = runCatching {
            val libraryMenu = bodies.marked(LIBRARY_MENU)
            // Use the library's own performing-artist accessor so separators and artist
            // identities match the destinations users already see in SPW.
            bodies.asSequence().filter { it.member.owner == libraryMenu.member.owner }
                .flatMap { it.calls.asSequence() }
                .filter { it.opcode == Opcodes.INVOKESTATIC && it.target.descriptor == "($TRACK)Ljava/util/List;" }
                .map { it.target }.distinct()
                .single { target ->
                    jar.bodies(target.owner).single { it.member == target }.calls.any {
                        it.target == Member("com/xuncorp/voxzen/data/entity/Track", "getArtist", "()Ljava/lang/String;")
                    }
                }
        }.onFailure { AmllLog.warn("播放器歌手导航不可用", it) }.getOrNull()

        private fun List<Body>.marked(marker: String): Body =
            singleOrNull { body -> body.markers.any { it.startsWith(marker) } } ?: error("无法唯一确认原生页面组件：$marker")

        private fun JarFile.bodies(owner: String): List<Body> =
            getInputStream(requireNotNull(getJarEntry("$owner.class"))).use { read(it.readBytes()) }

        private fun read(bytes: ByteArray): List<Body> {
            val reader = ClassReader(bytes)
            val bodies = mutableListOf<Body>()
            reader.accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(access: Int, name: String, descriptor: String,
                    signature: String?, exceptions: Array<out String>?): MethodVisitor {
                    val markers = mutableListOf<String>()
                    val calls = mutableListOf<Call>()
                    val lambdaTargets = mutableListOf<Member>()
                    bodies += Body(Member(reader.className, name, descriptor), access, markers, calls, lambdaTargets)
                    return object : MethodVisitor(Opcodes.ASM9) {
                        var constant: Int? = null
                        override fun visitInsn(opcode: Int) { constant = if (opcode in Opcodes.ICONST_0..Opcodes.ICONST_5) opcode - Opcodes.ICONST_0 else null }
                        override fun visitIntInsn(opcode: Int, operand: Int) { constant = if (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH) operand else null }
                        override fun visitVarInsn(opcode: Int, variable: Int) { constant = null }
                        override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) { constant = null }
                        override fun visitTypeInsn(opcode: Int, type: String) { constant = null }
                        override fun visitLdcInsn(value: Any?) {
                            constant = value as? Int
                            if (value is String) markers += value
                        }
                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                            calls += Call(Member(owner, name, descriptor), opcode, constant)
                            constant = null
                        }
                        override fun visitInvokeDynamicInsn(name: String, descriptor: String, bootstrap: Handle,
                            vararg arguments: Any?) {
                            if (bootstrap.owner == "java/lang/invoke/LambdaMetafactory") {
                                val target = arguments.getOrNull(1) as? Handle
                                if (target?.tag == Opcodes.H_INVOKESTATIC)
                                    lambdaTargets += Member(target.owner, target.name, target.desc)
                            }
                            constant = null
                        }
                    }
                }
            }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            return bodies
        }
    }
}
