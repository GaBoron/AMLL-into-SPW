package io.github.gaboron.amllspw.core

import java.lang.ref.Cleaner
import java.lang.ref.Reference

/** Release explicitly for services, or on collection for transient Compose state. */
internal class NativeHandle(private val id: Long, release: (Long) -> Unit) : AutoCloseable {
    private class Release(val id: Long, val release: (Long) -> Unit) : Runnable {
        override fun run() = release(id)
    }

    private val cleanable = cleaner.register(this, Release(id, release))

    fun <T> access(action: (Long) -> T): T = try {
        action(id)
    } catch (failure: IllegalStateException) {
        io.github.gaboron.amllspw.telemetry.Telemetry.fault(io.github.gaboron.amllspw.telemetry.Fault.jni_fail)
        throw failure
    } catch (failure: LinkageError) {
        io.github.gaboron.amllspw.telemetry.Telemetry.fault(io.github.gaboron.amllspw.telemetry.Fault.jni_fail)
        throw failure
    } finally {
        Reference.reachabilityFence(this)
    }
    override fun close() = cleanable.clean()

    companion object {
        private val cleaner = Cleaner.create()
    }
}
