/** 每次提交都替换本插件的整组信息。换成自己的稳定插件 ID 和显示名称。 */
public final class FooterExample {
    private static final String ID = "example.lyrics";
    private static final String NAME = "示例歌词插件";

    // keys 和 values 按相同下标配对，From 行由 AMLL 自动生成。
    public static boolean submit(String id, String path, String source, String author) {
        return Receiver.send("FooterReceiver", "submitFooter", ID, NAME, id, path,
            new String[]{"匹配来源", "翻译作者"}, new String[]{source, author});
    }

    public static boolean clear(String id, String path) {
        return Receiver.send("FooterReceiver", "clearFooter", ID, id, path);
    }

    // ID 标识谁提交信息，song.provider() 标识谁正在播放，两者可以不同。
    public static boolean submitExternal(Receiver.External song, String source) {
        return Receiver.send("FooterReceiver", "submitExternalFooter", ID, NAME,
            song.endpoint(), song.provider(), song.sessionId(), song.revision(), song.uri(),
            new String[]{"匹配来源"}, new String[]{source});
    }

    public static boolean clearExternal(Receiver.External song) {
        return Receiver.send("FooterReceiver", "clearExternalFooter", ID,
            song.endpoint(), song.provider(), song.sessionId(), song.revision(), song.uri());
    }
}
