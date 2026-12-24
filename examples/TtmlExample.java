/** 在后台线程调用。下面三个方法对应三种用户操作，不要在一次刷新里依次执行。 */
public final class TtmlExample {
    // 补充原始 XML，保留本地 TTML 的优先级。正偏移延后显示，不改 XML 的时间戳。
    public static boolean submit(String id, String path, String xml, long offsetMs) {
        return Receiver.send("TtmlReceiver", "submitTtml", id, path, xml, offsetMs);
    }

    // 仅当你的插件负责选择歌词来源时使用。空字符串表示跟随宿主当前的普通歌词。
    public static boolean select(String id, String path, String xml, long offsetMs) {
        return Receiver.send("TtmlReceiver", "selectLyrics", id, path, xml, xml.isEmpty() ? 0L : offsetMs);
    }

    // 用户撤回选择时恢复本地发现。不要在旧下载任务结束时清除新选择。
    public static boolean clear(String id, String path) {
        return Receiver.send("TtmlReceiver", "clearTtml", id, path);
    }
}
