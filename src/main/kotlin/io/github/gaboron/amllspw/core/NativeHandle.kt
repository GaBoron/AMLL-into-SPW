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
    } finally {
        Reference.reachabilityFence(this)
    }
    override fun close() = cleanable.clean()

    companion object {
        private val cleaner = Cleaner.create()
    }
}
