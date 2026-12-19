package io.github.gaboron.amllspw.hdr

import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.interop.ComRef
import io.github.gaboron.amllspw.interop.checkHr
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Pixmap

internal interface HdrOutput : AutoCloseable {
    fun present(x: Int, y: Int, pixels: Pixmap)
    fun hide()
}

internal class HdrTargetUnavailable(windowStatus: Int, canvasStatus: Int?) : IllegalStateException() {
    // Only include the two HRESULTs. Diagnostic logs intentionally omit exception messages.
    val status = "window=0x${windowStatus.toUInt().toString(16)} " +
        "canvas=${canvasStatus?.let { "0x${it.toUInt().toString(16)}" } ?: "none"}"
}

/**
 * SPW's Skiko swap chain is RGBA8. A transparent DirectComposition visual on the same
 * HWND gives just the highlights linear FP16 output without replacing the host renderer,
 * creating an input window or changing desktop settings.
 */
internal class WindowsHdrOutput private constructor() : HdrOutput {
    private val resources = ArrayDeque<ComRef>()
    private fun own(ref: ComRef) = ref.also { resources.addFirst(it) }

    private lateinit var device: ComRef
    private lateinit var context: ComRef
    private lateinit var factory: ComRef
    private lateinit var composition: ComRef
    private lateinit var target: ComRef
    private lateinit var visual: ComRef
    private var chain: ComRef? = null
    private var buffer: ComRef? = null
    private var width = 0
    private var height = 0
    private var visible = false
    private var left = 0
    private var top = 0

    private fun initialize(window: Pointer, canvas: Pointer?) {
        val d3d = PointerByReference()
        val immediate = PointerByReference()
        val create = d3d11.getFunction("D3D11CreateDevice")
        // Hardware, BGRA interop, default feature levels, D3D11_SDK_VERSION.
        checkHr(create.invokeInt(arrayOf(null, 1, null, 0x20, null, 0, 7, d3d, null, immediate)))
        device = own(ComRef(d3d.value))
        context = own(ComRef(immediate.value))
        device.query("54ec77fa-1377-44e6-8c32-88fd5f44c84c").use { dxgi ->
            dxgi.output(7).use { adapter -> // IDXGIDevice::GetAdapter, IDXGIObject::GetParent
                factory = own(adapter.output(6, GUID("50c83a1c-e072-4c48-87b0-3630fa36a6d0")))
            }
            val result = PointerByReference()
            val createComposition = dcomp.getFunction("DCompositionCreateDevice")
            checkHr(createComposition.invokeInt(arrayOf(dxgi.pointer,
                GUID("c37ea93a-e7aa-450d-b16f-9746cb0407f3"), result)))
            composition = own(ComRef(result.value))
        }
        target = own(createTarget(window, canvas))
        visual = own(composition.output(7)) // CreateVisual
    }

    private fun createTarget(window: Pointer, canvas: Pointer?): ComRef {
        // Each HWND has only one topmost DirectComposition target. A non-topmost
        // target on the frame would sit behind the opaque Skia child.
        val result = PointerByReference()
        val status = composition.call(6, window, 1, result) // CreateTargetForHwnd
        if (status < 0) {
            val retry = canvas?.let { composition.call(6, it, 1, result) }
            if (retry == null || retry < 0) throw HdrTargetUnavailable(status, retry)
            AmllLog.detail { "HDR 主窗口绑定失败 0x${status.toUInt().toString(16)}，已改用播放画布" }
        }
        return ComRef(checkNotNull(result.value))
    }

    private fun createChain(w: Int, h: Int): ComRef {
        // DXGI_SWAP_CHAIN_DESC1: R16G16B16A16_FLOAT, flip sequential, premultiplied alpha.
        Memory(48).use { desc ->
            desc.write(0, intArrayOf(w, h, 10, 0, 1, 0, 0x20, 2, 0, 3, 1, 0), 0, 12)
            factory.output(24, device.pointer, desc, null).use { swap ->
                val next = own(swap.query("94d99bdb-f1f8-4ab0-b236-7da0170edab1"))
                val flags = IntByReference()
                next.checkCall(37, SCRGB, flags) // IDXGISwapChain3::CheckColorSpaceSupport
                check(flags.value and 1 != 0) { "scRGB presentation unsupported" }
                next.checkCall(38, SCRGB) // SetColorSpace1
                visual.checkCall(15, next.pointer) // SetContent
                return next
            }
        }
    }

    private fun resize(w: Int, h: Int) {
        buffer?.close()
        buffer = null
        val current = chain
        if (current == null) chain = createChain(w, h)
        else current.checkCall(13, 0, w, h, 0, 0) // ResizeBuffers, preserving format and count
        buffer = checkNotNull(chain).output(9, 0, GUID("6f15aaf2-d208-4e89-9ab4-489535d34f9c"))
        width = w
        height = h
    }

    override fun present(x: Int, y: Int, pixels: Pixmap) {
        val info = pixels.info
        require(info.colorType == ColorType.RGBA_F16 && pixels.addr != 0L &&
            pixels.rowBytes >= info.width * 8 && info.width > 0 && info.height > 0)
        val resized = width != info.width || height != info.height
        if (resized) resize(info.width, info.height)
        // UpdateSubresource copies the borrowed Skia pixels before returning.
        context.callVoid(48, checkNotNull(buffer).pointer, 0, null, Pointer(pixels.addr), pixels.rowBytes, 0)
        checkNotNull(chain).checkCall(8, 0, 0) // Present
        if (!visible || resized || x != left || y != top) {
            // The float overloads follow the animation overloads in the COM vtable.
            visual.checkCall(4, x.toFloat())
            visual.checkCall(6, y.toFloat())
            if (!visible) target.checkCall(3, visual.pointer) // SetRoot
            composition.checkCall(3) // Commit
            visible = true
            left = x
            top = y
        }
    }

    override fun hide() {
        if (!visible) return
        target.checkCall(3, null)
        composition.checkCall(3)
        visible = false
    }

    override fun close() {
        try {
            hide()
        } finally {
            visible = false
            buffer?.close()
            buffer = null
            while (resources.isNotEmpty()) resources.removeFirst().close()
        }
    }

    companion object {
        // Keep the modules containing the COM vtables loaded for the lifetime of the renderer.
        private val d3d11 by lazy { NativeLibrary.getInstance("d3d11") }
        private val dcomp by lazy { NativeLibrary.getInstance("dcomp") }
        private const val SCRGB = 1 // DXGI_COLOR_SPACE_RGB_FULL_G10_NONE_P709

        fun open(window: Pointer, canvas: Pointer? = null): WindowsHdrOutput {
            val output = WindowsHdrOutput()
            try {
                output.initialize(window, canvas)
                return output
            } catch (failure: Throwable) {
                output.close()
                throw failure
            }
        }
    }
}
