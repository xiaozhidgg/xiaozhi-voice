package com.xiaozhi.voice.client.caption;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.OpusDecoder;
import com.xiaozhi.voice.audio.opus.LwjglOpusDecoder;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** All decoding, resampling and socket I/O is isolated from the game and voice paths. */
public final class LiveCaptions implements AutoCloseable {
    private static final int MAX_STREAMS=3, MAX_FRAMES=12;
    private static final long MS=1_000_000, IDLE=900*MS, STALE=350*MS, GAP=40*MS;
    private static final long HANDSHAKE=1700*MS, FRAME=AudioFormat.FRAME_MILLIS*MS;
    // One handshake of compressed audio plus the normal jitter queue (97 frames per speaker).
    private static final int OPENING_FRAMES=MAX_FRAMES+(int)(HANDSHAKE/FRAME);
    private record Feed(UUID speaker, CaptionSettings.Channel type, byte[] opus, long time) {}
    private record Response(Stream stream,XfyunRtasr.Event event) {}
    public record Line(UUID speaker, CaptionSettings.Channel channel, String text, boolean finalText, long expiresAt) { }
    public enum Status { OFF, READY, CONNECTING, ACTIVE, PAUSED, FAILED }
    public record Diagnostics(Status status, int activeStreams, int closingStreams, int queuedFrames, long inputFrames,
                              long sentChunks, long droppedFrames, long partialResults, long finalResults,
                              long handshakeMs, long firstTextMs, long retryMs, String failure) {
        public static final Diagnostics OFF = new Diagnostics(Status.OFF,0,0,0,0,0,0,0,0,-1,-1,0,"");
    }

    private final String app, key;
    private final XfyunRtasr.Open transport;
    private final Supplier<OpusDecoder> decoderFactory;
    private final LongSupplier nanoTime;
    private final ArrayBlockingQueue<Feed> inbox=new ArrayBlockingQueue<>(64);
    private final ArrayBlockingQueue<Response> events=new ArrayBlockingQueue<>(96);
    private final Set<UUID> muted=ConcurrentHashMap.newKeySet();
    private final Map<UUID,Stream> active=new HashMap<>();
    private final Set<Stream> finishing=new HashSet<>();
    private final LinkedHashMap<UUID,Line> lines=new LinkedHashMap<>();
    private final ScreenCaptions screen = new ScreenCaptions();
    private final ScheduledExecutorService worker;
    private volatile List<Line> rendered=List.of();
    private volatile Status status=Status.READY;
    private volatile Diagnostics diagnostics=Diagnostics.OFF;
    private final java.util.concurrent.atomic.AtomicLong inputFrames=new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong inboxDrops=new java.util.concurrent.atomic.AtomicLong();
    private long sentChunks, droppedFrames, partialResults, finalResults, handshakeMs=-1, firstTextMs=-1;
    private String failure="";
    private volatile boolean paused, closed, inputFinished;
    private long nextOpen;
    private int consecutiveFailures;

    public LiveCaptions(String app,String key){this(app,key,XfyunRtasr.transport(),LwjglOpusDecoder::new);}
    LiveCaptions(String app,String key,XfyunRtasr.Open transport,Supplier<OpusDecoder> decoderFactory) {
        this(app,key,transport,decoderFactory,System::nanoTime);
    }
    LiveCaptions(String app,String key,XfyunRtasr.Open transport,Supplier<OpusDecoder> decoderFactory,LongSupplier nanoTime) {
        this.nanoTime=nanoTime;
        this.app=app;this.key=key;this.transport=transport;this.decoderFactory=decoderFactory;
        worker=Executors.newSingleThreadScheduledExecutor(r->{var thread=new Thread(r,"xiaozhi-live-captions");thread.setDaemon(true);return thread;});
        worker.scheduleAtFixedRate(this::tick,0,5,TimeUnit.MILLISECONDS);
    }
    public List<Line> lines(){return paused||closed?List.of():rendered.stream().filter(l->!muted.contains(l.speaker())).toList();}
    public List<Line> screenLines() {
        if (closed || paused) return List.of();
        var visible = screen.view(nanoTime.getAsLong());
        return muted.isEmpty() ? visible : visible.stream().filter(l -> !muted.contains(l.speaker())).toList();
    }
    public void configureScreen(boolean enabled, CaptionSettings.Retention value) {
        screen.configure(enabled, value, nanoTime.getAsLong());
    }
    public Status status(){return paused?Status.PAUSED:status;}
    public Diagnostics diagnostics(){return diagnostics;}
    private void publishDiagnostics(long now){
        int queued = inbox.size();
        for (var stream : active.values()) queued += stream.frames.size();
        diagnostics = new Diagnostics(status(),active.size(),finishing.size(),queued,inputFrames.get(),sentChunks,
                inboxDrops.get()+droppedFrames,partialResults,finalResults,handshakeMs,firstTextMs,
                Math.max(0,(nextOpen-now)/MS),failure);
    }
    public void audio(UUID speaker,CaptionSettings.Channel channel,byte[] opus) {
        if(closed||paused||inputFinished||muted.contains(speaker)||opus.length==0||opus.length>1275)return;
        inputFrames.incrementAndGet();
        var frame=new Feed(speaker,channel,opus,nanoTime.getAsLong()); // UDP packet data is immutable after decoding.
        if(!inbox.offer(frame)){
            if(inbox.poll()!=null)inboxDrops.incrementAndGet();
            if(!inbox.offer(frame))inboxDrops.incrementAndGet();
        }
    }
    public void mute(UUID id,boolean value){
        if(value){muted.add(id);inbox.removeIf(f->f.speaker().equals(id));screen.remove(id);}
        else muted.remove(id);
    }
    /** Drain the last audio and request a final result without accepting new input. */
    public void finishInput(){inputFinished=true;}
    public void pause(boolean value){paused=value;if(value){inbox.clear();screen.clear();}}
    public void reset(){
        inbox.clear();
        if(!closed)try{worker.execute(this::clear);}catch(RejectedExecutionException ignored){}
    }
    @Override public void close(){
        if(closed)return;closed=true;inbox.clear();rendered=List.of();screen.clear();
        worker.execute(this::clear);worker.shutdown();
    }
    private void clear(){
        active.values().forEach(Stream::abort);finishing.forEach(Stream::abort);
        active.clear();finishing.clear();events.clear();lines.clear();rendered=List.of();screen.clear();
    }

    private void tick(){
        if(closed)return;
        long now=nanoTime.getAsLong();
        if(paused){clear();publishDiagnostics(now);return;}
        try {
            for(var s:List.copyOf(active.values())) if(muted.contains(s.id)) retire(s,true);
            for(var s:List.copyOf(finishing)) if(muted.contains(s.id)) retire(s,true);
            lines.keySet().removeIf(muted::contains);
            Response response;
            while((response=events.poll())!=null) handle(response,now);
            Feed feed;
            while((feed=inbox.poll())!=null){
                if(paused||closed||muted.contains(feed.speaker()))continue;
                if(now-feed.time()>STALE){droppedFrames++;continue;}
                Stream s=active.get(feed.speaker());
                if(s!=null&&s.type!=feed.type()) {retire(s,true);s=null;}
                if(s==null&&active.size()+finishing.size()<MAX_STREAMS&&now>=nextOpen){
                    s=new Stream(feed,now);active.put(s.id,s);
                    Stream stream=s;
                    s.link=transport.connect(app,key,e->{ if(!closed)events.offer(new Response(stream,e)); });
                }
                if(s!=null){
                    s.last=feed.time();
                    int limit=s.startupLag>0?OPENING_FRAMES:MAX_FRAMES;
                    if(s.frames.size()>=limit){s.frames.removeFirst();droppedFrames++;}
                    s.frames.addLast(feed);
                }else droppedFrames++;
            }
            for(Stream s:List.copyOf(active.values())) service(s,now);
            for(Stream s:List.copyOf(finishing)) if(now-s.finished>=2500*MS)retire(s,true);
            lines.values().removeIf(l->now>=l.expiresAt());
            rendered=List.copyOf(lines.values());
            status=active.values().stream().anyMatch(s->s.started)?Status.ACTIVE
                : now<nextOpen?Status.FAILED : !active.isEmpty()?Status.CONNECTING:Status.READY;
        } catch(RuntimeException | LinkageError error){
            clear();backoff(now,"pipeline_error");status=Status.FAILED;
        }
        publishDiagnostics(now);
    }
    private void handle(Response response,long now){
        Stream s=response.stream(); var e=response.event();
        if(s.closed||muted.contains(s.id)||paused)return;
        switch(e.kind()){
            case STARTED -> {
                if(s.started)return;
                if(now-s.created>HANDSHAKE){retire(s,true);backoff(now,"handshake_timeout");return;}
                s.started=true;consecutiveFailures=0;failure="";handshakeMs=(now-s.created)/MS;
                s.startupLag=s.frames.isEmpty()?0:Math.min(HANDSHAKE,Math.max(0,now-s.frames.peekFirst().time()));
            }
            case CLOSED -> { if(s.finished==0)backoff(now,"connection_closed");retire(s,false); }
            case ERROR -> {
                String code=e.text();
                backoff(now,code.matches("[0-9]{1,8}")&&!code.equals("0")?"XF-"+code:"transport_error");
                retire(s,true);
            }
            case RESULT -> {
                if(e.text().isBlank()||e.segment()<s.segment||e.segment()==s.segment&&s.finalized)return;
                s.segment=e.segment();s.finalized=e.finalText();
                if(s.firstAudio!=0 && !s.firstText){firstTextMs=Math.max(0,(now-s.firstAudio)/MS);s.firstText=true;}
                if(e.finalText())finalResults++;else partialResults++;
                var current=active.get(s.id);
                if(current!=null && current!=s && current.segment>=0)return;
                var line = new Line(s.id,s.type,e.text(),e.finalText(),now+(e.finalText()?4700:2600)*MS);
                lines.remove(s.id);lines.put(s.id,line);
                if (!closed && !paused && !muted.contains(s.id)) screen.update(line, now);
                if(lines.size()>6) lines.remove(lines.keySet().iterator().next());
            }
        }
    }
    private void service(Stream s,long now){
        if(paused||closed||muted.contains(s.id)){retire(s,true);return;}
        if(!s.started){ if(now-s.created>HANDSHAKE){retire(s,true);backoff(now,"handshake_timeout");}return; }
        if(s.sending!=null){
            if(!s.sending.isDone()) {if(now-s.sent>1500*MS){retire(s,true);backoff(now,"upload_timeout");}return;}
            if(s.sending.isCompletedExceptionally()){retire(s,true);backoff(now,"upload_failed");return;}
            s.sending=null;
        }
        // Retain the measured startup delay for the entire backlog, not just the first chunk.
        // It can only shrink: later upload stalls still hit the normal stale-frame cutoff.
        long bound=STALE+s.startupLag;
        while(!s.frames.isEmpty()&&now-s.frames.peekFirst().time()>bound){s.frames.removeFirst();droppedFrames++;}
        if(s.frames.isEmpty())s.startupLag=0;
        boolean ending=inputFinished || now-s.last>=IDLE;
        if(s.sent!=0 && (now<s.nextSend || now-s.sent<36*MS))return;
        // Pad an unmatched 20 ms tail before it reaches the stale-frame cutoff.
        if(s.frames.size()>=2 || !s.frames.isEmpty() && (ending || now-s.last>=100*MS)){
            s.startupLag=Math.min(s.startupLag,Math.max(0,now-s.frames.peekFirst().time()));
            byte[] chunk=new byte[1280];
            s.pcm.convert(s.decoder.decode(s.frames.removeFirst().opus()),chunk,0);
            if(!s.frames.isEmpty())s.pcm.convert(s.decoder.decode(s.frames.removeFirst().opus()),chunk,640);
            if(!paused&&!closed&&!muted.contains(s.id)){
                s.sending=s.link.audio(chunk);
                sentChunks++;
                if(s.firstAudio==0)s.firstAudio=now;
                s.nextSend=s.nextSend==0||now-s.nextSend>GAP ? now+GAP : s.nextSend+GAP;
                s.sent=now;
            }
        }else if(ending){
            if(s.sent==0){retire(s,true);return;}
            s.link.finish(); s.finished=now; s.releaseDecoder();
            active.remove(s.id,s);finishing.add(s);
        }
    }
    private void retire(Stream s,boolean abort){
        active.remove(s.id,s);finishing.remove(s);
        if(abort)s.abort();else s.closeLocal();
    }
    private void backoff(long now,String code){
        failure=code;
        nextOpen=Math.max(nextOpen,now+Math.min(60,3L<<Math.min(5,consecutiveFailures++))*1000*MS);
    }
    private final class Stream {
        final UUID id; final CaptionSettings.Channel type; final CaptionPcm pcm=new CaptionPcm();
        final ArrayDeque<Feed> frames=new ArrayDeque<>();
        OpusDecoder decoder; XfyunRtasr.Channel link; CompletableFuture<?> sending;
        boolean started,closed,finalized,firstText; int segment=-1;
        final long created; long last,sent,nextSend,finished,firstAudio;
        long startupLag=HANDSHAKE;
        Stream(Feed first,long time){id=first.speaker();type=first.type();created=time;decoder=decoderFactory.get();}
        void releaseDecoder(){ if(decoder!=null){decoder.close();decoder=null;} }
        void closeLocal(){closed=true;frames.clear();releaseDecoder();}
        void abort(){ if(link!=null)link.abort();closeLocal(); }
    }
}
