import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 宿主读取描述、打开面板、发送操作，最后关闭会话。 */
public final class PanelExample {
    public interface Panel {
        Map<String, Object> getDescriptor();
        List<Map<String, Object>> render(String session, Map<String, String> context);
        void action(String session, Map<String, String> context, String action, int value);
        void close(String session);
    }

    public static class Settings implements Panel {
        // 每次打开都有自己的会话。示例只保留本次打开期间的设置。
        private final Map<String, Integer> levels = new ConcurrentHashMap<>();

        public Map<String, Object> getDescriptor() {
            return Map.of("label", "示例面板", "width", 320, "svg",
                "<svg viewBox='0 0 24 24' xmlns='http://www.w3.org/2000/svg'><circle cx='12' cy='12' r='8'/></svg>");
        }

        public List<Map<String, Object>> render(String session, Map<String, String> context) {
            // render 会反复执行。只读取已有数据，不在这里请求网络或扫描文件。
            int level = levels.getOrDefault(session, 50);
            return List.of(
                Map.of("type", "text", "id", "song", "text", "歌曲 ID：" + context.getOrDefault("trackId", "")),
                Map.of("type", "slider", "id", "level", "text", "强度", "action", "set", "value", level),
                Map.of("type", "progress", "id", "progress", "value", level / 100.0),
                Map.of("type", "button", "id", "reset", "text", "恢复默认", "action", "reset")
            );
        }

        public void action(String session, Map<String, String> context, String action, int value) {
            // action 来自控件的 action 字段。滑块给出整数，按钮的 value 为 0。
            if ("set".equals(action) && value >= 0 && value <= 100) levels.put(session, value);
            if ("reset".equals(action)) levels.remove(session);
        }

        public void close(String session) {
            levels.remove(session);
        }
    }
}
