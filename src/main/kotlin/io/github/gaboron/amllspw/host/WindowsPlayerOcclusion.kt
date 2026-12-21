package io.github.gaboron.amllspw.host

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinUser.*
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import io.github.gaboron.amllspw.ui.WindowFrameInsets
import java.awt.Rectangle
import java.awt.Window
import java.awt.geom.Area

private interface PlayerDwm : StdCallLibrary {
    fun DwmGetWindowAttribute(window: HWND, attribute: Int, value: IntByReference, size: Int): Int
    fun DwmGetWindowAttribute(window: HWND, attribute: Int, value: RECT, size: Int): Int
}

private interface PlayerUser32 : StdCallLibrary {
    fun GetDpiForWindow(window: HWND): Int
    fun GetSystemMetricsForDpi(index: Int, dpi: Int): Int
    fun GetTopWindow(parent: HWND?): HWND?
    fun GetWindowRgnBox(window: HWND, bounds: RECT): Int
    fun SetThreadDpiAwarenessContext(context: Pointer): Pointer?
}

/** Probe the host HWND only. An ambiguous window or failed sample leaves rendering enabled. */
internal class WindowsPlayerOcclusion private constructor(private val target: HWND) {
    fun isCovered(): Boolean = try {
        // DWM returns physical coordinates, so query monitor bounds in the same DPI context.
        val previous = windows.SetThreadDpiAwarenessContext(perMonitorAwareV2)
        if (previous == null) false else try {
            sample()
        } finally {
            windows.SetThreadDpiAwarenessContext(previous)
        }
    } catch (_: Exception) {
        false
    }

    private fun sample(): Boolean {
        if (!user.IsWindowVisible(target) || minimized(target)) return true
        // Shell cloaking can lag after a restore. A foreground HWND is on the active desktop.
        if (cloaked(target) == true && user.GetForegroundWindow() != target) return true
        if (windows.GetTopWindow(null) == target) return false
        val bounds = frameBounds(target) ?: return false
        val exposed = Area()
        if (!user.EnumDisplayMonitors(null, null, { _, _, monitor, _ ->
                exposed.add(Area(bounds.intersection(monitor.rectangle())))
                1
            }, null).booleanValue()) return false

        var reachedTarget = false
        user.EnumWindows({ window, _ ->
            if (window == target) {
                reachedTarget = true
                false
            } else {
                if (!exposed.isEmpty) subtractOccluder(window, exposed)
                true
            }
        }, null)
        // Confirm the target is still in the enumerated stack even if the area became empty.
        return reachedTarget && exposed.isEmpty
    }

    private fun subtractOccluder(window: HWND, exposed: Area) {
        if (!user.IsWindowVisible(window)) return
        val style = user.GetWindowLong(window, GWL_STYLE)
        if (style and WS_MINIMIZE != 0) return
        val exStyle = user.GetWindowLong(window, GWL_EXSTYLE)
        if (exStyle and (WS_EX_LAYERED or WS_EX_TRANSPARENT or WS_EX_NOREDIRECTIONBITMAP) != 0) return
        val bounds = frameBounds(window) ?: return
        if (!exposed.intersects(bounds) || cloaked(window) != false || windows.GetWindowRgnBox(window, RECT()) != 0) return
        // A floating window can have rounded corners even though DWM reports rectangular bounds.
        val corner = if (style and WS_MAXIMIZE != 0) 0 else (12 * windows.GetDpiForWindow(window).coerceAtLeast(96) + 95) / 96
        exposed.subtract(opaqueWindowArea(bounds, corner))
    }

    private fun minimized(window: HWND) = user.GetWindowLong(window, GWL_STYLE) and WS_MINIMIZE != 0

    private fun cloaked(window: HWND): Boolean? {
        val result = IntByReference()
        if (dwm.DwmGetWindowAttribute(window, DWMWA_CLOAKED, result, Int.SIZE_BYTES) != 0) return null
        return result.value != 0
    }

    private fun frameBounds(window: HWND): Rectangle? {
        val bounds = RECT()
        if (dwm.DwmGetWindowAttribute(window, DWMWA_EXTENDED_FRAME_BOUNDS, bounds, bounds.size()) != 0) return null
        return bounds.rectangle().takeUnless { it.isEmpty }
    }

    companion object {
        private const val DWMWA_EXTENDED_FRAME_BOUNDS = 9
        private const val DWMWA_CLOAKED = 14
        private const val WS_EX_NOREDIRECTIONBITMAP = 0x00200000
        private const val SM_CXSIZEFRAME = 32
        private const val SM_CYSIZEFRAME = 33
        private const val SM_CXPADDEDBORDER = 92
        private val perMonitorAwareV2 by lazy { Pointer.createConstant(-4L) }
        private val user by lazy { User32.INSTANCE }
        private val dwm by lazy { Native.load("dwmapi", PlayerDwm::class.java) }
        private val windows by lazy { Native.load("user32", PlayerUser32::class.java) }

        fun open(window: Window): WindowsPlayerOcclusion? = try {
            val pointer = Native.getWindowPointer(window)
            if (pointer == null) null else WindowsPlayerOcclusion(HWND(pointer)).also { it.isCovered() }
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }

        /** Query Win32 maximized frame border insets only when the host HWND is confirmed maximized. */
        fun maximizedFrameInsets(window: Window?): WindowFrameInsets? {
            if (window == null || !System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return null
            return try {
                val pointer = Native.getWindowPointer(window) ?: return null
                val hwnd = HWND(pointer)
                if (user.GetWindowLong(hwnd, GWL_STYLE) and WS_MAXIMIZE == 0) return null
                val dpi = windows.GetDpiForWindow(hwnd)
                if (dpi <= 0) return null
                val frameX = windows.GetSystemMetricsForDpi(SM_CXSIZEFRAME, dpi)
                val frameY = windows.GetSystemMetricsForDpi(SM_CYSIZEFRAME, dpi)
                val padding = windows.GetSystemMetricsForDpi(SM_CXPADDEDBORDER, dpi)
                if (frameX <= 0 || frameY <= 0 || padding < 0) return null
                WindowFrameInsets(frameX + padding, frameY + padding, frameX + padding, frameY + padding)
            } catch (_: Exception) {
                null
            } catch (_: LinkageError) {
                null
            }
        }
    }
}

private fun RECT.rectangle() = Rectangle(left, top, right - left, bottom - top)

internal fun opaqueWindowArea(bounds: Rectangle, corner: Int): Area {
    val horizontal = Rectangle(bounds).apply { grow(0, -corner) }
    val vertical = Rectangle(bounds).apply { grow(-corner, 0) }
    return Area(horizontal).apply { add(Area(vertical)) }
}
