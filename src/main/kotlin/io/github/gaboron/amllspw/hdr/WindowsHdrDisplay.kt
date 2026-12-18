package io.github.gaboron.amllspw.hdr

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference

/** Windows x64 COM. Only interfaces returned with an owned reference are wrapped. */
internal class ComRef(val pointer: Pointer) : AutoCloseable {
    private fun method(slot: Int) = Function.getFunction(pointer.getPointer(0).getPointer(slot * 8L))

    fun call(slot: Int, vararg args: Any?): Int = method(slot).invokeInt(arrayOf(pointer, *args))

    fun callVoid(slot: Int, vararg args: Any?) = method(slot).invokeVoid(arrayOf(pointer, *args))

    fun checkCall(slot: Int, vararg args: Any?) = checkHr(call(slot, *args))

    fun output(slot: Int, vararg args: Any?): ComRef {
        val result = PointerByReference()
        checkCall(slot, *args, result)
        return ComRef(checkNotNull(result.value))
    }

    fun query(iid: String) = output(0, GUID(iid))

    override fun close() {
        call(2) // IUnknown::Release
    }
}

internal fun checkHr(result: Int) {
    check(result >= 0) { "HRESULT 0x${result.toUInt().toString(16)}" }
}

internal data class HdrDisplay(val monitor: Long, val whiteNits: Float, val peakNits: Float) {
    fun lyricLevel(bright: Boolean): Float {
        // scRGB 1.0 represents 80 cd/m². Keep normal highlights near desktop white.
        val nits = if (bright) peakNits else minOf(whiteNits * 1.35f, peakNits)
        return nits / 80f
    }
}

/** Use the output driving the window, even when the rendering GPU owns no connectors. */
internal object WindowsHdrDisplay {
    private val user by lazy { NativeLibrary.getInstance("user32") }
    private val dxgi by lazy { NativeLibrary.getInstance("dxgi") }
    private const val OUTPUT6 = "068346e8-aaec-4b84-add7-137f513f77a1"
    private const val FACTORY2 = "50c83a1c-e072-4c48-87b0-3630fa36a6d0"
    private const val HDR10 = 12 // DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020
    private const val NOT_FOUND = 0x887a0002.toInt()

    fun monitor(window: Pointer): Long =
        Pointer.nativeValue(user.getFunction("MonitorFromWindow").invokePointer(arrayOf(window, 0)))

    fun read(monitor: Long): HdrDisplay? {
        if (monitor == 0L) return null
        val factory = PointerByReference()
        checkHr(dxgi.getFunction("CreateDXGIFactory1").invokeInt(arrayOf(GUID(FACTORY2), factory)))
        // A fresh factory reflects HDR toggles, mode switches and hot-plugged screens.
        ComRef(factory.value).use { root ->
            Memory(152).use { desc ->
                root.enumerate(12) { adapter -> // IDXGIFactory1::EnumAdapters1
                    adapter.enumerate(7) { output -> // IDXGIAdapter::EnumOutputs
                        output.checkCall(7, desc) // IDXGIOutput::GetDesc
                        if (desc.getLong(88) == monitor) {
                            output.query(OUTPUT6).use { it.checkCall(27, desc) } // GetDesc1
                            if (desc.getInt(100) != HDR10) return null
                            val peak = desc.getFloat(140)
                            if (!peak.isFinite() || peak !in 80f..10_000f) return null
                            val white = sdrWhite(desc.getWideString(0)) ?: return null
                            return if (peak > white) HdrDisplay(monitor, white, peak) else null
                        }
                    }
                }
            }
        }
        return null
    }

    private inline fun ComRef.enumerate(slot: Int, visit: (ComRef) -> Unit) {
        val result = PointerByReference()
        var index = 0
        while (true) {
            val status = call(slot, index++, result)
            if (status == NOT_FOUND) return
            checkHr(status)
            ComRef(result.value).use(visit)
        }
    }

    // Match the GDI source name, then ask for the target's SDR white slider.
    // DISPLAYCONFIG_PATH_INFO has a 20-byte source followed by a 48-byte target.
    private fun sdrWhite(device: String): Float? {
        val paths = IntByReference()
        val modes = IntByReference()
        val active = 2 // QDC_ONLY_ACTIVE_PATHS
        if (user.getFunction("GetDisplayConfigBufferSizes").invokeInt(arrayOf(active, paths, modes)) != 0 ||
            paths.value <= 0 || modes.value <= 0) return null
        Memory(72L * paths.value).use { routes ->
            Memory(64L * modes.value).use { details ->
                if (user.getFunction("QueryDisplayConfig").invokeInt(
                        arrayOf(active, paths, routes, modes, details, null)) != 0) return null
            }
            Memory(84).use { request ->
                fun query(type: Int, bytes: Int, offset: Long): Boolean {
                    request.setInt(0, type)
                    request.setInt(4, bytes)
                    request.setLong(8, routes.getLong(offset)) // adapter LUID
                    request.setInt(16, routes.getInt(offset + 8)) // source or target id
                    return user.getFunction("DisplayConfigGetDeviceInfo").invokeInt(arrayOf(request)) == 0
                }
                for (i in 0 until paths.value) {
                    val offset = i * 72L
                    if (!query(1, 84, offset) || request.getWideString(20) != device) continue
                    if (!query(11, 24, offset + 20)) return null
                    return (request.getInt(20) * .08f).takeIf { it in 80f..10_000f }
                }
            }
        }
        return null
    }
}
