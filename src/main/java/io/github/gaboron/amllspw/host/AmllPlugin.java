package io.github.gaboron.amllspw.host;

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint;
import com.xuncorp.spw.workshop.api.PluginContext;
import com.xuncorp.spw.workshop.api.SpwPlugin;
import com.xuncorp.spw.workshop.api.WorkshopApi;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.management.*;
import javax.management.openmbean.CompositeData;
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
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import static java.lang.foreign.ValueLayout.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** SPW's name tag; all actual playback display is outside the JVM. */
public final class AmllPlugin extends SpwPlugin {
    public AmllPlugin(PluginContext context) { super(context); }

    private ScheduledExecutorService mailroom;
    private static volatile External external;
    private static long lastExternalScan;
    private static long externalLyricsRevision=-1;
    private static volatile String audioPath = "";
    private static long lastSpectrum;
    private static volatile String localTrackId="";
    private static volatile PanelLease panel;
    private static long lastPanelDraw;
    private final List<ObjectName> endpoints = new ArrayList<>();
    @Override public synchronized void start() {
        if (session != 0) return;
        long ticket = send(1, 0, 0, null);
        if (ticket <= 0) throw new IllegalStateException("Rust 窗口启动失败：" + ticket);
        session = ticket;
        lastExternalScan=0; external=null;externalLyricsRevision=-1;
        try {
            prepareCoverDecoder(ticket);
            for (var kind : List.of("TtmlReceiver", "FooterReceiver", "CoverReceiver", "RebuiltPlayer")) {
                var name = new ObjectName("io.github.gaboron.amllspw:type=" + kind + (kind.equals("RebuiltPlayer")?",version=2":",version=1"));
                ManagementFactory.getPlatformMBeanServer().registerMBean(new Intake(kind), name);
                endpoints.add(name);
            }
            mailroom = Executors.newSingleThreadScheduledExecutor(r -> {
                var t = new Thread(r, "amll-native-host-mail"); t.setDaemon(true); return t;
            });
            mailroom.execute(() -> {
                if (session != ticket) return;
                try {
                    var p = WorkshopApi.playback();
                    var current = p.getCurrentMediaItem();
                    if (current != null) {
                        var bridge = new Playback();
                        bridge.onBeforeLoadLyrics(current);
                        bridge.onLyricsLinesUpdated(p.getLyricsLines());
                        bridge.onIsPlayingChanged(p.isPlaying());
                    }
                } catch (RuntimeException ignored) { /* Standalone smoke or host not ready yet. */ }
            });
            mailroom.scheduleWithFixedDelay(() -> deliverHostRequests(ticket), 30, 30, TimeUnit.MILLISECONDS);
        } catch (JMException | RuntimeException e) {
            stop();
            throw new IllegalStateException("AMLL 三个受理窗口未全部登记", e);
        }
    }

    @Override public synchronized void stop() {
        long old = session;
        session = 0;
        external=null;
        PanelLease prior=panel; panel=null;
        if(prior!=null)Thread.startVirtualThread(()->closePanel(prior));
        if (mailroom != null) { mailroom.shutdownNow(); mailroom = null; }
        for (var name : endpoints) {
            try { ManagementFactory.getPlatformMBeanServer().unregisterMBean(name); }
            catch (JMException e) { System.err.println("AMLL 撤销登记失败：" + name + " " + e); }
        }
        endpoints.clear();
        if (old != 0) send(2, old, 0, null);
    }

    private static void prepareCoverDecoder(long ticket) {
        try (var input = AmllPlugin.class.getResourceAsStream("/native/ffmpeg/windows-x64/ffmpeg.exe")) {
            if (input == null || !System.getProperty("os.name", "").startsWith("Windows")) return;
            var folder = Files.createTempDirectory("amll-cover-codec-");
            folder.toFile().deleteOnExit();
            var file = folder.resolve("ffmpeg.exe");
            Files.copy(input, file);
            file.toFile().deleteOnExit();
            send(17, ticket, 0, file.toString().getBytes(UTF_8));
        } catch (IOException e) { System.err.println("AMLL 动态封面解码器未装载：" + e.getMessage()); }
    }

    private static void deliverHostRequests(long ticket) {
        if (session != ticket) return;
        try {
            long now=System.nanoTime();
            if(lastExternalScan==0 || now-lastExternalScan>=500_000_000L){
                lastExternalScan=now;receiveExternal(ticket,now);
            }
            if(external==null && now-lastSpectrum>=100_000_000L){
                lastSpectrum=now; receiveSpectrum(ticket);
            }
            long order = send(9, ticket, 0, null);
            if(session!=ticket)return;
            if(order==-10||order==-11||order<=-1000){
                panelCommand(ticket,order);return;
            }
            if(panel!=null&&now-lastPanelDraw>=400_000_000L){
                lastPanelDraw=now;renderPanel(ticket);
            }
            if(order==-1)return;
            var source=external;
            if(source!=null){
                controlExternal(source, order); return;
            }
            var player = WorkshopApi.playback();
            if (order == -2) { if (player.isPlaying()) player.pause(); else player.play(); }
            else if (order == -3) player.previous();
            else if (order == -4) player.next();
            else if (order >= 0) player.seekTo(order);
        } catch (RuntimeException e) { System.err.println("AMLL 宿主操作未交付：" + e.getMessage()); }
    }

    @Override public void update() { stop(); }
    @Override public void delete() { stop(); }

    private record PanelFrame(int kind,int id,int min,int max,int value,String label) {}
    private record PanelAction(String action,boolean slider) {}
    private record PanelProvider(ObjectName name,String label,int order) {}
    private static final class PanelLease {
        final String key=UUID.randomUUID().toString();
        final List<PanelProvider> providers;
        PanelProvider chosen;
        final Map<String,Integer> indices=new HashMap<>();
        final Map<Integer,PanelAction> operations=new HashMap<>();
        PanelLease(List<PanelProvider> providers){this.providers=providers;}
        int id(String k){return indices.size()>=281&&!indices.containsKey(k)?-1:
            indices.computeIfAbsent(k,x->indices.size()+19);}
    }
    private static List<PanelProvider> pullPanels(){
        var server=ManagementFactory.getPlatformMBeanServer();
        var choices=new ArrayList<PanelProvider>();
        try {
            for(var name:server.queryNames(new ObjectName("io.github.gaboron.amllspw:type=PlayerPanel,version=1,*"),null)
                .stream().limit(18).toList()){
                try {
                    if(server.getAttribute(name,"Descriptor") instanceof Map<?,?> meta &&
                        meta.get("label") instanceof String label&&!label.isBlank())
                        choices.add(new PanelProvider(name,label,asInt(meta.get("order"),0)));
                } catch(JMException|RuntimeException ignored){}
            }
        }catch(MalformedObjectNameException impossible){throw new IllegalStateException(impossible);}
        choices.sort(java.util.Comparator.comparingInt(PanelProvider::order).thenComparing(PanelProvider::label));
        return List.copyOf(choices);
    }
    private static Map<String,String> panelContext(){
        return external!=null?Map.of("trackId","","path",""):
            Map.of("trackId",localTrackId==null?"":localTrackId,"path",audioPath);
    }
    private static void panelCommand(long ticket,long action){
        if(action==-10){
            if(panel==null)panel=new PanelLease(pullPanels());
        }else if(action==-11){
            PanelLease old=panel;panel=null;
            closePanel(old);sendPanel(ticket,"",List.of());return;
        }else if(panel!=null){
            long packed=-1000-action;
            int id=(int)(packed/4096),value=(int)(packed%4096)-2048;
            if(panel.chosen==null){
                if(id>=0&&id<panel.providers.size())panel.chosen=panel.providers.get(id);
            }else if(id==18){
                closePanel(panel);panel.chosen=null;panel.indices.clear();panel.operations.clear();
            }else{
                var operation=panel.operations.get(id);
                if(operation!=null)try{
                    ManagementFactory.getPlatformMBeanServer().invoke(panel.chosen.name(),"action",
                        new Object[]{panel.key,panelContext(),operation.action(),operation.slider()?value:0},
                        new String[]{"java.lang.String","java.util.Map","java.lang.String","int"});
                } catch(JMException|RuntimeException ignored){}
            }
        }
        renderPanel(ticket);
    }
    private static void closePanel(PanelLease p){
        if(p!=null&&p.chosen!=null)try{
            ManagementFactory.getPlatformMBeanServer().invoke(p.chosen.name(),"close",new Object[]{p.key},
                new String[]{"java.lang.String"});
        }catch(JMException|RuntimeException ignored){}
    }
    private static void renderPanel(long ticket){
        var p=panel;
        if(p==null||session!=ticket)return;
        var rows=new ArrayList<PanelFrame>();
        if(p.chosen==null){
            for(int i=0;i<p.providers.size();i++)rows.add(new PanelFrame(1,i,0,0,0,p.providers.get(i).label()));
            if(rows.isEmpty()) rows.add(new PanelFrame(0,-1,0,0,0,"没有找到已注册的 PlayerPanel"));
            sendPanel(ticket,"扩展面板",rows);return;
        }
        rows.add(new PanelFrame(1,18,0,0,0,"返回扩展列表"));
        p.operations.clear();
        try {
            var reply=ManagementFactory.getPlatformMBeanServer().invoke(p.chosen.name(),"render",
                new Object[]{p.key,panelContext()},new String[]{"java.lang.String","java.util.Map"});
            flatten(p,rows,reply,"",0);
        }catch(JMException|RuntimeException e){
            rows.add(new PanelFrame(0,-1,0,0,0,"当前扩展暂不可用"));
        }
        sendPanel(ticket,p.chosen.label(),rows);
    }
    private static int asInt(Object v,int def){return v instanceof Number n?n.intValue():def;}
    private static void flatten(PanelLease p,List<PanelFrame> out,Object value,String prefix,int depth){
        if(depth>12||out.size()>=80||!(value instanceof List<?> list))return;
        for(Object item:list){
            if(out.size()>=80)break;
            if(!(item instanceof Map<?,?> row)||!(row.get("type") instanceof String type))continue;
            String label=row.get("text") instanceof String text?text:"";
            String key=prefix+"/"+Objects.toString(row.get("id"),"");
            String command=row.get("action") instanceof String action?action:"";
            switch(type){
                case "column","row","wrap" -> flatten(p,out,row.get("children"),key,depth+1);
                case "text","divider" -> out.add(new PanelFrame(0,-1,0,0,0,type.equals("divider")?"────────────────":label));
                case "button","slider" -> {
                    boolean slider=type.equals("slider");
                    boolean enabled=!Boolean.FALSE.equals(row.get("enabled"))&&!command.isBlank()&&!key.endsWith("/");
                    int id=enabled?p.id(key+":"+command):-1;
                    if(id>=0)p.operations.put(id,new PanelAction(command,slider));
                    int min=Math.max(-2048,Math.min(2047,asInt(row.get("min"),0)));
                    int max=Math.max(min,Math.max(-2048,Math.min(2047,asInt(row.get("max"),100))));
                    out.add(new PanelFrame(slider?3:(enabled?1:0),id,min,max,asInt(row.get("value"),min),label));
                }
                case "progress" -> out.add(new PanelFrame(2,-1,0,1000,
                    row.get("value") instanceof Number n?(int)(n.doubleValue()*1000):0,label));
                default -> { }
            }
        }
    }
    private static void sendPanel(long ticket,String title,List<PanelFrame> rows){
        try {
            var bytes=new ByteArrayOutputStream();
            try(var out=new DataOutputStream(bytes)){
                Playback.text(out,title.length()>1024?title.substring(0,1024):title);
                out.writeInt(rows.size());
                for(var row:rows) {
                    out.writeByte(row.kind());out.writeInt(row.id());out.writeInt(row.min());out.writeInt(row.max());out.writeInt(row.value());
                    Playback.text(out,row.label().length()>1200?row.label().substring(0,1200):row.label());
                }
            }
            if(session==ticket)send(30,ticket,0,bytes.toByteArray());
        }catch(IOException ignored){}
    }

    private static void receiveSpectrum(long ticket) {
        long position=send(22,ticket,0,null);
        String path=audioPath;
        if(position<0||path.isBlank())return;
        var server=ManagementFactory.getPlatformMBeanServer();
        try {
            for(var name:server.queryNames(new ObjectName("io.github.gaboron.amllspw:type=SpectrumSource,version=1,*"),null)
                .stream().sorted().limit(12).toList()){
                Object reply=server.invoke(name,"spectrum",new Object[]{path,position},new String[]{"java.lang.String","long"});
                if(!(reply instanceof Object[] data)||data.length<2||!(data[0] instanceof Number rate)
                    ||!(data[1] instanceof float[] low)||low.length==0||low.length>32768) continue;
                float[] samples=data.length>2&&data[2] instanceof float[] f&&f.length>0&&f.length<=32768?f:low;
                var bytes=new ByteArrayOutputStream(samples.length*4+4);
                try(var out=new DataOutputStream(bytes)){
                    out.writeInt(samples.length);for(float v:samples)out.writeFloat(v);
                }
                if(path.equals(audioPath)&&session==ticket&&external==null)
                    send(23,ticket,rate.longValue(),bytes.toByteArray());
                return;
            }
        }catch(JMException|IOException|RuntimeException ignored){ }
    }

    private record External(ObjectName object,CompositeData data) {
        String id() { return object.getCanonicalName()+"|"+word(data,"sessionId")+"|"+number(data,"trackRevision"); }
        String uri() { return word(data,"uri"); }
        boolean same(External other){return other!=null && id().equals(other.id()) && uri().equals(other.uri());}
    }
    private static Object field(CompositeData d,String k){return d.containsKey(k)?d.get(k):null;}
    private static String word(CompositeData d,String k){return field(d,k) instanceof String s?s:"";}
    private static long number(CompositeData d,String k){return field(d,k) instanceof Number n?n.longValue():0;}
    private static External externalOf(MBeanServer server,ObjectName name) {
        try {
            if(!Integer.valueOf(1).equals(server.getAttribute(name,"ProtocolVersion")))return null;
            if(!(server.getAttribute(name,"Snapshot") instanceof CompositeData d) || !Boolean.TRUE.equals(field(d,"active")))return null;
            return word(d,"provider").isBlank()||word(d,"sessionId").isBlank()||word(d,"uri").isBlank()?null:new External(name,d);
        } catch(JMException|RuntimeException ignored){return null;}
    }
    private static void receiveExternal(long ticket,long now) {
        var server=ManagementFactory.getPlatformMBeanServer();
        try {
            var sources=server.queryNames(new ObjectName("dev.gaboron.spw:type=ExternalPlayback,version=1,*"),null)
                .stream().limit(128).map(n->externalOf(server,n)).filter(Objects::nonNull).toList();
            var bytes=new ByteArrayOutputStream();
            try(var o=new DataOutputStream(bytes)){
                o.writeInt(sources.size());
                for(var source:sources){
                    o.writeLong(number(source.data(),"activatedAtNanos"));o.writeLong(number(source.data(),"updatedAtNanos"));
                    Playback.text(o,source.object().getCanonicalName());
                }
            }
            long chosen=send(20,ticket,now,bytes.toByteArray());
            External previous=external;
            if(chosen<0 || chosen>=sources.size()){
                if(previous!=null&&session==ticket){
                    external=null;externalLyricsRevision=-1;
                    send(3,ticket,0,fields("等待 SPW 恢复","",""));
                    try{
                        var p=WorkshopApi.playback();var current=p.getCurrentMediaItem();var bridge=new Playback();
                        if(current!=null)bridge.onBeforeLoadLyrics(current);
                        bridge.onLyricsLinesUpdated(p.getLyricsLines());bridge.onIsPlayingChanged(p.isPlaying());
                    }catch(RuntimeException ignored){}
                }
                return;
            }
            if(session!=ticket)return;
            External source=sources.get((int)chosen);
            var state=source.data();
            external=source;
            long duration=Math.max(0,number(state,"durationMs"));
            if(!source.same(previous)){
                externalLyricsRevision=-1;
                send(3,ticket,duration,fields(word(state,"title")+" / "+word(state,"artist"),source.id(),source.uri()));
            }
            boolean playing=Boolean.TRUE.equals(field(state,"playing"));
            long where=Math.max(0,number(state,"positionMs"));
            long sampled=number(state,"sampledAtNanos");
            double rate=field(state,"playbackSpeed") instanceof Number s?s.doubleValue():1.0;
            if(!Double.isFinite(rate)||rate<0.1||rate>8.0)rate=1.0;
            if(playing && sampled!=0)where+=(long)(Math.min(15_000_000_000L,Math.max(0,now-sampled))/1_000_000.0*rate);
            if(duration>0)where=Math.min(where,duration);
            if(previous==null || playing!=Boolean.TRUE.equals(field(previous.data(),"playing")) || !source.same(previous))
                send(6,ticket,playing?1:0,null);
            send(5,ticket,where,null);
            if(state.containsKey("volumePercent"))send(24,ticket,number(state,"volumePercent"),null);
            Object raw=server.getAttribute(source.object(),"Lyrics");
            if(!(raw instanceof CompositeData lyric)){
                if(externalLyricsRevision!=-1)send(11,ticket,0,fields(source.id(),source.uri(),""));
                externalLyricsRevision=-1;return;
            }
            long revision=number(lyric,"revision");
            if(revision==externalLyricsRevision||!word(lyric,"sessionId").equals(word(state,"sessionId"))
                ||number(lyric,"trackRevision")!=number(state,"trackRevision")||!source.uri().equals(word(lyric,"uri")))return;
            String fmt=word(lyric,"format"), content=word(lyric,"content");
            long offset=number(lyric,"offsetMs");
            if(content.length()>2_000_000||offset < -600_000||offset > 600_000)return;
            if(fmt.equals("lrc") && !word(lyric,"spl").isBlank())content=word(lyric,"spl");
            if(send(21,ticket,offset,fields(source.id(),source.uri(),fmt,content))>=0)externalLyricsRevision=revision;
        }catch(IOException|JMException|RuntimeException ignored){/* transient provider/host race */}
    }
    private static void controlExternal(External captured,long order){
        var server=ManagementFactory.getPlatformMBeanServer();
        var now=externalOf(server,captured.object());
        if(!captured.same(now))return;
        var data=now.data();
        boolean volume=order<=-200&&order>=-300;
        String command=volume?"volume":order>=0?"seek":switch((int)order){
            case -2 -> Boolean.TRUE.equals(field(data,"playing"))?"pause":"play";
            case -3 -> "previous"; case -4 -> "next"; default -> "";
        };
        if(command.isEmpty())return;
        try{
            server.invoke(now.object(),"control",new Object[]{word(data,"sessionId"),number(data,"trackRevision"),now.uri(),
                command,volume?-200-order:Math.max(order,0)},new String[]{"java.lang.String","long","java.lang.String","java.lang.String","long"});
        }catch(JMException|RuntimeException ignored){/* A provider is allowed to reject control. */}
    }

    public static final class Playback implements PlaybackExtensionPoint {
        @Override public String onBeforeLoadLyrics(MediaItem track) {
            if(external!=null)return null;
            audioPath=track.getPath()==null?"":track.getPath();
            localTrackId=track.getId();
            String caption = Stream.of(track.getTitle(), track.getArtist())
                .filter(Objects::nonNull).filter(s -> !s.isBlank()).collect(Collectors.joining(" / "));
            long ticket=session;
            long revision=ticket==0 ? -1 : send(3,ticket,track.getDuration(),fields(caption,track.getId(),track.getPath()));
            if(revision>0) {
                try {
                    WorkshopApi.library().getCoverById(track.getId()).thenAccept(data -> {
                        if(data!=null && data.length<=8*1024*1024 && session==ticket) send(18,ticket,revision,data);
                    });
                } catch(RuntimeException ignored) { /* Host may lack Library access; keep the default backdrop. */ }
            }
            return null;
        }

        @Override public void onLyricsLinesUpdated(List<LyricsLine> rows) {
            if (session == 0 || rows == null || external!=null) return;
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

        @Override public void onPositionUpdated(long ms) { if(external==null)notifyNative(5, ms, null); }
        @Override public void onIsPlayingChanged(boolean playing) { if(external==null)notifyNative(6, playing ? 1 : 0, null); }
        @Override public void onSeekTo(long ms) { if(external==null)notifyNative(7, ms, null); }
        @Override public void onStateChanged(State state) {
            if (external==null && (state == State.Idle || state == State.Ended || state == State.Buffering))
                notifyNative(6, 0, null);
        }

        private static void text(DataOutputStream out, String text) throws IOException {
            byte[] value = text == null ? new byte[0] : text.getBytes(UTF_8);
            out.writeInt(value.length);
            out.write(value);
        }
    }

    private static byte[] fields(String... parts) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            for (String field : parts) Playback.text(out, field);
        } catch (IOException e) { throw new UncheckedIOException(e); }
        return bytes.toByteArray();
    }

    // The catalog describes Java types because JMX still insists on a JVM clerk.
    private record Form(String name, int opcode, String... types) {}
    private static final class Intake implements DynamicMBean {
        private static final String S = "java.lang.String", A = "[Ljava.lang.String;";
        private final String name;
        private final List<Form> forms;
        Intake(String name) {
            this.name = name;
            forms = switch (name) {
                case "RebuiltPlayer" -> List.of();
                case "TtmlReceiver" -> List.of(new Form("submitTtml", 10, S,S,S,"long"),
                    new Form("selectLyrics", 11, S,S,S,"long"), new Form("clearTtml", 12, S,S));
                case "FooterReceiver" -> List.of(new Form("submitFooter", 13, S,S,S,S,A,A),
                    new Form("clearFooter", 14, S,S,S),
                    new Form("submitExternalFooter", 25, S,S,S,S,S,"long",S,A,A),
                    new Form("clearExternalFooter", 26, S,S,S,S,"long",S));
                default -> List.of(new Form("submitCover", 15, S,S,S,S),new Form("clearCover", 16, S,S,S),
                    new Form("submitExternalCover", 27, S,S,S,S,"long",S,S),
                    new Form("clearExternalCover", 28, S,S,S,S,"long",S));
            };
        }
        @Override public Object getAttribute(String key) throws AttributeNotFoundException {
            return switch (key) {
                case "ProtocolVersion" -> name.equals("RebuiltPlayer")?2:1;
                case "Active" -> session != 0 && (!name.equals("RebuiltPlayer") || send(31,session,0,null)==1);
                case "PanelApiVersion", "SpectrumApiVersion" -> {
                    if(!name.equals("RebuiltPlayer"))throw new AttributeNotFoundException(key);
                    yield 1;
                }
                default -> throw new AttributeNotFoundException(key);
            };
        }
        @Override public void setAttribute(Attribute a) throws AttributeNotFoundException {
            throw new AttributeNotFoundException(a.getName());
        }
        @Override public AttributeList getAttributes(String[] keys) {
            var out = new AttributeList();
            for (String key : keys) try { out.add(new Attribute(key, getAttribute(key))); }
            catch (AttributeNotFoundException ignored) {}
            return out;
        }
        @Override public AttributeList setAttributes(AttributeList ignored) { return new AttributeList(); }
        @Override public Object invoke(String action, Object[] a, String[] signature) {
            if (a == null || session == 0 || !forms.stream().anyMatch(f -> f.name().equals(action)
                && a.length == f.types().length && java.util.Arrays.equals(signature, f.types()))) return false;
            try {
                int op = forms.stream().filter(f -> f.name().equals(action)).findFirst().orElseThrow().opcode();
                if(op>=25)return invokeExternal(op,a);
                byte[] body; long value = 0;
                if (op == 10 || op == 11) { body = fields((String)a[0],(String)a[1],(String)a[2]); value=(Long)a[3]; }
                else if (op == 12) body = fields((String)a[0],(String)a[1]);
                else if (op == 13) {
                    String[] keys=(String[]) a[4], values=(String[]) a[5];
                    if (keys == null || values == null || keys.length!=values.length || keys.length>64) return false;
                    var buffer = new ByteArrayOutputStream();
                    try (var out = new DataOutputStream(buffer)) {
                        out.write(fields((String)a[2],(String)a[3],(String)a[0],(String)a[1]));
                        out.writeInt(keys.length);
                        for (int i=0;i<keys.length;i++) { if(keys[i]==null||values[i]==null)return false;
                            Playback.text(out,keys[i]); Playback.text(out,values[i]); }
                    }
                    body=buffer.toByteArray();
                }
                else if (op == 15) body=fields((String)a[1],(String)a[2],(String)a[0],(String)a[3]);
                else body=fields((String)a[1],(String)a[2],(String)a[0]);
                long ticket=session;
                return ticket!=0 && send(op,ticket,value,body)>=0;
            } catch (RuntimeException | IOException e) { return false; }
        }
        private boolean invokeExternal(int op,Object[] a) throws IOException {
            var state=external;
            if(state==null)return false;
            int index=op==25?2:1;
            if(!state.object().getCanonicalName().equals(a[index])||
                !word(state.data(),"provider").equals(a[index+1])||
                !word(state.data(),"sessionId").equals(a[index+2])||
                number(state.data(),"trackRevision")!=(Long)a[index+3]||
                !state.uri().equals(a[index+4]))return false;
            String provider=(String)a[0];
            byte[] body;
            int nativeOp;
            if(op==25){
                String[] keys=(String[])a[7],values=(String[])a[8];
                if(keys==null||values==null||keys.length!=values.length||keys.length>64)return false;
                var bytes=new ByteArrayOutputStream();
                try(var out=new DataOutputStream(bytes)){
                    out.write(fields(state.id(),state.uri(),provider,(String)a[1]));
                    out.writeInt(keys.length);
                    for(int i=0;i<keys.length;i++){
                        if(keys[i]==null||values[i]==null)return false;
                        Playback.text(out,keys[i]);Playback.text(out,values[i]);
                    }
                }
                body=bytes.toByteArray(); nativeOp=13;
            }else if(op==27){body=fields(state.id(),state.uri(),provider,(String)a[6]);nativeOp=15;}
            else{body=fields(state.id(),state.uri(),provider);nativeOp=op==26?14:16;}
            long ticket=session;
            return ticket!=0&&send(nativeOp,ticket,0,body)>=0;
        }
        @Override public MBeanInfo getMBeanInfo() {
            var attrs = new MBeanAttributeInfo[]{new MBeanAttributeInfo("ProtocolVersion","int","版本",true,false,false),
                new MBeanAttributeInfo("Active","boolean","是否受理",true,false,true)};
            if(name.equals("RebuiltPlayer"))attrs=new MBeanAttributeInfo[]{
                new MBeanAttributeInfo("Active","boolean","独立 Rust 播放窗可用",true,false,true),
                new MBeanAttributeInfo("PanelApiVersion","int","扩展面板协议",true,false,false),
                new MBeanAttributeInfo("SpectrumApiVersion","int","频谱协议",true,false,false)};
            var ops = forms.stream().map(f -> {
                var args = new MBeanParameterInfo[f.types().length];
                for(int i=0;i<args.length;i++) args[i]=new MBeanParameterInfo("arg"+i,f.types()[i],"公文栏");
                return new MBeanOperationInfo(f.name(),"转交 Rust 审批",args,"boolean",MBeanOperationInfo.ACTION);
            }).toArray(MBeanOperationInfo[]::new);
            return new MBeanInfo(getClass().getName(),name,attrs,null,ops,null);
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
