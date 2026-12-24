/** video 为本地视频绝对路径或 file: URI。撤回或换歌前保留文件。 */
public final class CoverExample {
    private static final String ID = "example.cover";

    // 宿主播放：id 和 path 都来自当前歌曲。path 是音频路径，video 是封面视频。
    public static boolean submit(String id, String path, String video) {
        return Receiver.send("CoverReceiver", "submitCover", ID, id, path, video);
    }

    public static boolean withMode(String id, String path, String video, String mode) {
        return Receiver.send("CoverReceiver", "submitCoverWithMode", ID, id, path, video, mode);
    }

    public static boolean clear(String id, String path) {
        return Receiver.send("CoverReceiver", "clearCover", ID, id, path);
    }

    // 外部音源：保持整组身份一致，不要用歌曲标题或音频路径替代 uri。
    public static boolean submitExternal(Receiver.External song, String video) {
        return Receiver.send("CoverReceiver", "submitExternalCover", ID,
            song.endpoint(), song.provider(), song.sessionId(), song.revision(), song.uri(), video);
    }

    public static boolean externalWithMode(Receiver.External song, String video, String mode) {
        return Receiver.send("CoverReceiver", "submitExternalCoverWithMode", ID,
            song.endpoint(), song.provider(), song.sessionId(), song.revision(), song.uri(), video, mode);
    }

    public static boolean clearExternal(Receiver.External song) {
        return Receiver.send("CoverReceiver", "clearExternalCover", ID,
            song.endpoint(), song.provider(), song.sessionId(), song.revision(), song.uri());
    }
}
