package io.github.gaboron.amllspw.interop

import java.lang.management.ManagementFactory
import javax.management.MBeanServer
import javax.management.ObjectName
import javax.management.StandardMBean

/** Process-local JMX MBean registration with synchronized, idempotent unregistration. */
internal open class MBeanBridge<T : Any>(
    endpoint: T,
    type: Class<T>,
    private val name: ObjectName,
    private val server: MBeanServer = ManagementFactory.getPlatformMBeanServer(),
) : AutoCloseable {
    private var closed = false

    init {
        server.registerMBean(StandardMBean(endpoint, type, false), name)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        if (server.isRegistered(name)) server.unregisterMBean(name)
        closed = true
    }
}
