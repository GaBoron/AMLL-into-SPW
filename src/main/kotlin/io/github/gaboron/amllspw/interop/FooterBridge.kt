package io.github.gaboron.amllspw.interop

import java.lang.management.ManagementFactory
import javax.management.MBeanServer
import javax.management.ObjectName

/** Independent of TTML delivery; the endpoint exists only during this plugin's lifetime. */
internal class FooterBridge(
    endpoint: FooterReceiverMBean,
    server: MBeanServer = ManagementFactory.getPlatformMBeanServer(),
) : MBeanBridge<FooterReceiverMBean>(endpoint, FooterReceiverMBean::class.java, NAME, server) {
    companion object { val NAME = ObjectName("io.github.gaboron.amllspw:type=FooterReceiver,version=1") }
}
