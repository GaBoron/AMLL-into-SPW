package io.github.gaboron.amllspw.interop

import java.lang.management.ManagementFactory
import javax.management.MBeanServer
import javax.management.ObjectName

/** Allows a companion plugin to select the rebuilt page instead of the native player menu. */
internal class RebuiltPlayerBridge(
    active: () -> Boolean,
    server: MBeanServer = ManagementFactory.getPlatformMBeanServer(),
) : MBeanBridge<RebuiltPlayerMBean>(
    object : RebuiltPlayerMBean {
        override fun isActive() = active()
        override fun getPanelApiVersion() = 1
        override fun getSpectrumApiVersion() = 1
    },
    RebuiltPlayerMBean::class.java,
    NAME,
    server,
) {
    companion object {
        private val NAME = ObjectName("io.github.gaboron.amllspw:type=RebuiltPlayer,version=2")
    }
}

interface RebuiltPlayerMBean {
    fun isActive(): Boolean
    fun getPanelApiVersion(): Int
    fun getSpectrumApiVersion(): Int
}
