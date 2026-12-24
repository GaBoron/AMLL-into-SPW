import java.lang.management.ManagementFactory;
import java.util.Arrays;
import javax.management.*;

/** 三种接收器共用的 JMX 调用。只处理本协议的 String、String[] 和 long。 */
public final class Receiver {
    private static final MBeanServer server = ManagementFactory.getPlatformMBeanServer();

    // 调用时重新检查，允许 AMLL 晚于发送插件启用或中途重启。
    static boolean send(String type, String operation, Object... args) {
        try {
            var name = new ObjectName("io.github.gaboron.amllspw:type=" + type + ",version=1");
            if (!server.isRegistered(name)) return false;
            if (!Integer.valueOf(1).equals(server.getAttribute(name, "ProtocolVersion"))) return false;
            if (!Boolean.TRUE.equals(server.getAttribute(name, "Active"))) return false;

            // JMX 要求精确的参数类型。可变参数里的 Long 要还原为基本类型 long。
            String[] types = new String[args.length];
            for (int i = 0; i < args.length; i++) {
                if (args[i] == null) return false;
                types[i] = args[i] instanceof Long ? "long" : args[i].getClass().getName();
            }
            // 旧版接收器可能没有选择歌词、外部曲目或指定封面模式的操作。
            for (var method : server.getMBeanInfo(name).getOperations()) {
                if (!method.getName().equals(operation)) continue;
                String[] signature = Arrays.stream(method.getSignature())
                    .map(MBeanParameterInfo::getType).toArray(String[]::new);
                if (Arrays.equals(signature, types)) {
                    return Boolean.TRUE.equals(server.invoke(name, operation, args, types));
                }
            }
        } catch (JMException | JMRuntimeException error) {
            // 检查与调用之间也可能停用。让调用方保留原有显示或回退流程。
            System.err.println(operation + " 调用失败：" + error.getClass().getSimpleName());
        }
        return false;
    }

    // 从外部音源同一次快照取得这五项。endpoint 是提供方 ObjectName 的规范名称。
    public record External(String endpoint, String provider, String sessionId, long revision, String uri) {}
}
