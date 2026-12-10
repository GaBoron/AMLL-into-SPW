package io.github.gaboron.amllspw.host;

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint;
import com.xuncorp.spw.workshop.api.PluginContext;
import com.xuncorp.spw.workshop.api.SpwPlugin;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import static java.lang.foreign.ValueLayout.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** SPW's name tag; all actual playback display is outside the JVM. */
public final class AmllPlugin extends SpwPlugin {
    public AmllPlugin(PluginContext context) { super(context); }

    @Override public synchronized void start() {
        if (session != 0) return;
        long ticket = send(1, 0, 0, null);
        if (ticket <= 0) throw new IllegalStateException("Rust 窗口启动失败：" + ticket);
        session = ticket;
    }

    @Override public synchronized void stop() {
        long old = session;
        session = 0;
        if (old != 0) send(2, old, 0, null);
    }

    @Override public void update() { stop(); }
    @Override public void delete() { stop(); }

    public static final class Playback implements PlaybackExtensionPoint {
        @Override public String onBeforeLoadLyrics(MediaItem track) {
            String caption = Stream.of(track.getTitle(), track.getArtist())
                .filter(Objects::nonNull).filter(s -> !s.isBlank()).collect(Collectors.joining(" / "));
            notifyNative(3, 0, (caption.isEmpty() ? track.getId() : caption).getBytes(UTF_8));
            return null;
        }

        @Override public void onLyricsLinesUpdated(List<LyricsLine> rows) {
            if (session == 0) return;
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeInt(rows.size());
                for (var row : rows) {
                    out.writeLong(row.getStartTime());
                    out.writeLong(row.getEndTime());
                    text(out, row.getPureMainText());
                    text(out, row.getPureSubText());
                    out.writeInt(row.getLyricsCells().size());
                    for (var cell : row.getLyricsCells()) {
                        out.writeLong(cell.getStartTime());
                        out.writeLong(cell.getEndTime());
                        text(out, cell.getText());
                    }
                }
            } catch (IOException e) { throw new UncheckedIOException(e); }
            notifyNative(4, 0, bytes.toByteArray());
        }

        @Override public void onPositionUpdated(long ms) { notifyNative(5, ms, null); }
        @Override public void onIsPlayingChanged(boolean playing) { notifyNative(6, playing ? 1 : 0, null); }
        @Override public void onSeekTo(long ms) { notifyNative(7, ms, null); }
        @Override public void onStateChanged(State state) {
            if (state == State.Idle || state == State.Ended || state == State.Buffering)
                notifyNative(6, 0, null);
        }

        private static void text(DataOutputStream out, String text) throws IOException {
            byte[] value = text == null ? new byte[0] : text.getBytes(UTF_8);
            out.writeInt(value.length);
            out.write(value);
        }
    }

    // The handle is kept alive for the native window thread. No other logic is smuggled into the JVM.
    private static volatile long session;
    private static final Arena LIFETIME = Arena.ofShared();
    private static volatile MethodHandle dispatch;

    private static synchronized MethodHandle load() throws IOException {
        if (dispatch != null) return dispatch;
        String name = System.mapLibraryName("amll_native");
        var dir = Files.createTempDirectory("amll-mod-counter-");
        dir.toFile().deleteOnExit();
        var library = dir.resolve(name);
        try (var input = AmllPlugin.class.getResourceAsStream("/native/amll-rust/" + name)) {
            if (input == null) throw new IOException("缺少这个平台的 Rust 原生库：" + name);
            Files.copy(input, library);
        }
        library.toFile().deleteOnExit();
        dispatch = Linker.nativeLinker().downcallHandle(
            SymbolLookup.libraryLookup(library, LIFETIME).find("amll_mod_dispatch").orElseThrow(),
            FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_INT));
        return dispatch;
    }

    private static long send(int op, long ticket, long value, byte[] body) {
        try {
            MethodHandle entry = dispatch == null ? load() : dispatch;
            if (body == null || body.length == 0)
                return (long) entry.invokeExact(op, ticket, value, MemorySegment.NULL, 0);
            try (var arena = Arena.ofConfined()) {
                return (long) entry.invokeExact(op, ticket, value, arena.allocateFrom(JAVA_BYTE, body), body.length);
            }
        } catch (RuntimeException | Error e) { throw e; }
        catch (Throwable e) { throw new IllegalStateException("Rust 收发室不可用", e); }
    }

    private static void notifyNative(int op, long value, byte[] body) {
        long ticket = session;
        if (ticket != 0) send(op, ticket, value, body);
    }
}
