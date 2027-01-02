package io.github.gaboron.amllspw.interop

import java.lang.management.ManagementFactory
import javax.management.MBeanServer
import javax.management.ObjectName

/** In-process discovery across isolated plugin class loaders. Opens no port or network service. */
internal class TtmlBridge(
    endpoint: TtmlReceiverMBean,
    server: MBeanServer = ManagementFactory.getPlatformMBeanServer(),
) : MBeanBridge<TtmlReceiverMBean>(endpoint, TtmlReceiverMBean::class.java, NAME, server) {
    companion object { val NAME = ObjectName("io.github.gaboron.amllspw:type=TtmlReceiver,version=1") }
}
