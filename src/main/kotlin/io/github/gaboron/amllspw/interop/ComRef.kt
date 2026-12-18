package io.github.gaboron.amllspw.interop

import com.sun.jna.Function
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Guid.GUID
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
