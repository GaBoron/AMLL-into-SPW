package io.github.gaboron.amllspw.host

import com.sun.jna.NativeLibrary
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.ptr.FloatByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import io.github.gaboron.amllspw.interop.ComRef
import io.github.gaboron.amllspw.interop.checkHr
import io.github.gaboron.amllspw.spectrum.OutputMeter
import kotlin.math.pow

/** Read only our render session. Never open a capture stream or use the device-wide mix as input. */
internal class WindowsSessionMeter : OutputMeter {
    private val ole = NativeLibrary.getInstance("ole32")
    private val pid = ProcessHandle.current().pid().toInt()
    private val integer = IntByReference()
    private val scalar = FloatByReference()
    private val owned = ArrayDeque<ComRef>()
    private var retryAt = 0L
    private var source: Source? = null

    init {
        checkHr(ole.getFunction("CoInitializeEx").invokeInt(arrayOf(null, 0))) // MTA
    }

    private inner class Source(device: ComRef, session: ComRef) {
        private fun own(ref: ComRef) = ref.also { owned.addFirst(it) }
        private val control = own(session.query(SESSION_CONTROL))
        private val meter = own(session.query(SESSION_METER))
        private val volume = own(session.query(SESSION_VOLUME))
        private val endpoint = own(device.output(3, GUID(ENDPOINT_VOLUME), 23, null))

        fun read(includePeak: Boolean): Float? {
            if (control.intValue(3) != 1) return null // AudioSessionStateActive
            if (volume.intValue(6) != 0 || endpoint.intValue(15) != 0) return 0f
            val peak = if (includePeak) meter.floatValue(3) else 1f // IAudioMeterInformation::GetPeakValue
            val sessionGain = volume.floatValue(4) // ISimpleAudioVolume::GetMasterVolume
            val deviceDb = endpoint.floatValue(8) // IAudioEndpointVolume::GetMasterVolumeLevel
            return peak * sessionGain * 10f.pow(deviceDb / 20f)
        }
    }

    private fun ComRef.intValue(slot: Int): Int {
        checkCall(slot, integer)
        return integer.value
    }

    private fun ComRef.floatValue(slot: Int): Float {
        checkCall(slot, scalar)
        return scalar.value
    }

    override fun peak(): Float? = read(includePeak = true)
    override fun outputScale(): Float? = read(includePeak = false)

    private fun read(includePeak: Boolean): Float? {
        if (source == null && System.nanoTime() - retryAt < 0L) return null
        val active = source ?: connect()?.also { source = it }
        try {
            active?.read(includePeak)?.let { return it }
        } catch (_: IllegalStateException) {
            // Device removal can invalidate an existing session before its state changes.
        }
        disconnect()
        return null
    }

    private fun connect(): Source? {
        val result = PointerByReference()
        checkHr(ole.getFunction("CoCreateInstance").invokeInt(arrayOf(
            GUID("BCDE0395-E52F-467C-8E3D-C4579291692E"), null, 1,
            GUID("A95664D2-9614-4F35-A746-DE8DB63617E6"), result)))
        ComRef(checkNotNull(result.value)).use { enumerator ->
            // SPW can render to a non-default output device.
            enumerator.output(3, 0, 1).use { devices -> // EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE)
                repeat(devices.intValue(3)) { index ->
                    devices.output(4, index).use { device -> findSession(device)?.let { return it } }
                }
            }
        }
        return null
    }

    private fun findSession(device: ComRef): Source? {
        device.output(3, GUID(SESSION_MANAGER), 23, null).use { manager ->
            manager.output(5).use { sessions ->
                repeat(sessions.intValue(3)) { index ->
                    sessions.output(4, index).use { session ->
                        session.query(SESSION_CONTROL).use { control ->
                            // Only S_OK identifies a single process. Skip shared sessions.
                            if (control.call(14, integer) == 0 && integer.value == pid &&
                                control.intValue(3) == 1) return Source(device, session)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun disconnect() {
        source = null
        while (owned.isNotEmpty()) owned.removeFirst().close()
        retryAt = System.nanoTime() + 500_000_000L
    }

    override fun close() {
        disconnect()
        ole.getFunction("CoUninitialize").invokeVoid(emptyArray())
    }

    private companion object {
        const val SESSION_MANAGER = "77AA99A0-1BD6-484F-8BC7-2C654C9A9B6F"
        const val SESSION_CONTROL = "BFB7FF88-7239-4FC9-8FA2-07C950BE9C6D"
        const val SESSION_METER = "C02216F6-8C67-4B5B-9D00-D008E73E0064"
        const val SESSION_VOLUME = "87CE5498-68D6-44E5-9215-6DA47EF883D8"
        const val ENDPOINT_VOLUME = "5CDF2C82-841E-4546-9722-0CF74078229A"
    }
}
