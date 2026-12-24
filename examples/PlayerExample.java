import java.lang.management.ManagementFactory;
import java.util.Map;
import javax.management.*;

/** 独立运行时用 JMX 模拟宿主。实际插件只需检测能力并管理注册与注销。 */
public final class PlayerExample {
    private static final MBeanServer server = ManagementFactory.getPlatformMBeanServer();
    private static final String DOMAIN = "io.github.gaboron.amllspw:type=";

    public static void checkHost() throws JMException {
        var host = new ObjectName(DOMAIN + "RebuiltPlayer,version=2");
        if (!server.isRegistered(host)) {
            System.out.println("当前 JVM 未发现重构播放页，独立运行时正常。");
            return;
        }
        System.out.println("重构播放页启用：" + server.getAttribute(host, "Active"));
        System.out.println("面板版本：" + server.getAttribute(host, "PanelApiVersion"));
        System.out.println("频谱版本：" + server.getAttribute(host, "SpectrumApiVersion"));
    }

    public static void main(String[] args) throws JMException {
        checkHost();
        // 将 example.player 换成自己的插件 ID。生产环境在启用时注册，在停用时注销。
        var panel = new ObjectName(DOMAIN + "PlayerPanel,version=1,provider=example.player");
        var spectrum = new ObjectName(DOMAIN + "SpectrumSource,version=1,provider=example.player");
        server.registerMBean(new StandardMBean(new PanelExample.Settings(), PanelExample.Panel.class), panel);
        try {
            server.registerMBean(new StandardMBean(new SpectrumExample.Demo(), SpectrumExample.Source.class), spectrum);
            try {
                preview(panel, spectrum);
            } finally {
                server.unregisterMBean(spectrum);
            }
        } finally {
            // 只注销本次成功注册的对象。第二个注册失败时也能清理第一个。
            server.unregisterMBean(panel);
        }
    }

    // 在真实播放页里，以下调用由 AMLL 发起。这里用代理经 JMX 调用同样的接口。
    static void preview(ObjectName panelName, ObjectName spectrumName) {
        var panel = JMX.newMBeanProxy(server, panelName, PanelExample.Panel.class);
        var song = Map.of("trackId", "123", "path", "demo.flac");
        String session = "preview";
        System.out.println(panel.getDescriptor().get("label"));
        try {
            panel.action(session, song, "set", 75);
            System.out.println("调整后：" + panel.render(session, song).get(1).get("value"));
            panel.action(session, song, "reset", 0);
            System.out.println("恢复后：" + panel.render(session, song).get(1).get("value"));
        } finally {
            panel.close(session);
        }

        var source = JMX.newMBeanProxy(server, spectrumName, SpectrumExample.Source.class);
        Object[] frame = source.spectrum(song.get("path"), 500L);
        if (frame != null) System.out.println(frame[0] + " Hz，频谱点数 " + ((float[]) frame[1]).length);
    }
}
