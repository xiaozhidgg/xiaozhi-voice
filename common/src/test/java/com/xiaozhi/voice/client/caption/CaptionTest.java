package com.xiaozhi.voice.client.caption;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.OpusDecoder;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class CaptionTest {
    @Test void credentialsAreNotInRequestAndSignatureIsEncoded() {
        var uri=XfyunRtasr.requestUri("testApp","not_a_real_key",123456789L);
        assertEquals("wss",uri.getScheme());assertEquals("rtasr.xfyun.cn",uri.getHost());
        assertTrue(uri.getRawQuery().startsWith("appid=testApp&ts=123456789&signa="));
        assertFalse(uri.toString().contains("not_a_real_key"));
        assertEquals(uri,XfyunRtasr.requestUri("testApp","not_a_real_key",123456789L));
        assertNotEquals(uri,XfyunRtasr.requestUri("testApp","another_test_key",123456789L));
    }
    @Test void parsesFirstWordCandidateAndPartialOrFinalResults(){
        var words=List.of(Map.of("cw",List.of(Map.of("w","你好"),Map.of("w","错误候选"))),Map.of("cw",List.of(Map.of("w","！"))));
        var nested=Map.of("cn",Map.of("st",Map.of("type","1","rt",List.of(Map.of("ws",words)))),"seg_id",7);
        var gson=new Gson();
        var result=gson.toJson(Map.of("action","result","code","0","data",gson.toJson(nested)));
        var actual=XfyunRtasr.parse(result);
        assertEquals("你好！",actual.text());assertEquals(7,actual.segment());assertFalse(actual.finalText());
        var finalData=Map.of("cn",Map.of("st",Map.of("type","0","rt",List.of(Map.of("ws",words)))),"seg_id",7);
        assertTrue(XfyunRtasr.parse(gson.toJson(Map.of("action","result","data",gson.toJson(finalData)))).finalText());
    }
    @Test void produces320MonoSamplesPer20msAndWhisperTakesPrecedence(){
        byte[] pcm=new byte[AudioFormat.FRAME_BYTES],out=new byte[640];
        var source=ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
        while(source.hasRemaining()){source.putShort((short)2000).putShort((short)1000);}
        new CaptionPcm().convert(pcm,out,0);
        assertEquals(1500,ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).getShort(638));
        assertEquals(CaptionSettings.Channel.WHISPER,CaptionSettings.Channel.of(true,true));
    }
    @Test void optInColorsPersistIndependently(){
        var cfg=new CaptionSettings();assertFalse(cfg.enabled());
        assertEquals(0x55FF55,cfg.color(CaptionSettings.Channel.WHISPER));
        cfg.apply(true,"demo","fake",0xEEEEFF,0x112233,0x44FF22);
        var p=new Properties();cfg.write(p);var restored=new CaptionSettings();restored.read(p);
        assertTrue(restored.enabled());assertEquals(0x112233,restored.color(CaptionSettings.Channel.GROUP));
        assertEquals(0xEEEEFF,restored.color(CaptionSettings.Channel.NEARBY));
        assertEquals(0x44FF22,restored.color(CaptionSettings.Channel.WHISPER));
        assertThrows(IllegalArgumentException.class,()->CaptionSettings.parseColor("blue"));
    }
    @Test void displayModesAreIndependentAndOldConfigsKeepScreenCaptions() {
        var p = new Properties();
        p.setProperty("captions.enabled", "true");
        p.setProperty("captions.xfyun.appId", "testApp");
        p.setProperty("captions.xfyun.apiKey", "sample_key");
        var cfg = new CaptionSettings();
        cfg.read(p);
        assertTrue(cfg.enabled());
        assertEquals(new CaptionSettings.Display(true, false), cfg.display());
        for (boolean screen : new boolean[]{false, true}) {
            for (boolean bubbles : new boolean[]{false, true}) {
                var display = new CaptionSettings.Display(screen, bubbles);
                cfg.setDisplay(display);
                cfg.write(p);
                var restored = new CaptionSettings();
                restored.read(p);
                assertEquals(display, restored.display());
                assertTrue(restored.enabled(), "Display choices do not change transcription opt-in");
            }
        }
    }
    @Test void diagnosticErrorsIncludeOnlySafeCodes() throws Exception {
        XfyunRtasr.Open open=(app,key,cb)->{
            cb.accept(new XfyunRtasr.Event(XfyunRtasr.Kind.ERROR,0,false,"10106"));
            return new XfyunRtasr.Channel(){
                public CompletableFuture<?> audio(byte[] b){throw new AssertionError("must not upload before handshake");}
                public CompletableFuture<?> finish(){return CompletableFuture.completedFuture(null);}
                public void abort(){}
            };
        };
        try(var live=new LiveCaptions("fixture_app","not_a_real_key",open,()->new OpusDecoder(){
            public byte[] decode(byte[] enc){return new byte[3840];}public void close(){}
        })){
            live.audio(UUID.randomUUID(),CaptionSettings.Channel.NEARBY,new byte[]{1});
            for(int i=0;i<90&&live.diagnostics().failure().isEmpty();i++)Thread.sleep(10);
            var d=live.diagnostics();
            assertEquals(LiveCaptions.Status.FAILED,d.status());
            assertEquals("XF-10106",d.failure());
            assertTrue(d.retryMs()>0);
            assertFalse(d.toString().contains("not_a_real_key"));
        }
    }

    @Test void separateSpeakerStreamsUpdateOwnLineAndMutedPlayerProducesNothing() throws Exception {
        var callbacks=new LinkedBlockingQueue<Consumer<XfyunRtasr.Event>>();
        var sent=new LinkedBlockingQueue<byte[]>();
        XfyunRtasr.Open open=(app,key,cb)->{
            callbacks.add(cb);cb.accept(new XfyunRtasr.Event(XfyunRtasr.Kind.STARTED,0,false,""));
            return new XfyunRtasr.Channel(){
                public CompletableFuture<?> audio(byte[] b){sent.add(b);return CompletableFuture.completedFuture(null);}
                public CompletableFuture<?> finish(){return CompletableFuture.completedFuture(null);}
                public void abort(){}
            };
        };
        try(var live=new LiveCaptions("app","key",open,()->new OpusDecoder(){
            public byte[] decode(byte[] enc){return new byte[3840];}public void close(){}
        })){
            live.configureScreen(true, new CaptionSettings.Retention(5,15));
            UUID a=UUID.randomUUID(),b=UUID.randomUUID(),muted=UUID.randomUUID();live.mute(muted,true);
            live.audio(muted,CaptionSettings.Channel.NEARBY,new byte[]{1});
            for(int i=0;i<2;i++)live.audio(a,CaptionSettings.Channel.GROUP,new byte[]{2});
            var cb1=callbacks.poll(2,TimeUnit.SECONDS);assertNotNull(cb1);assertEquals(1280,Objects.requireNonNull(sent.poll(2,TimeUnit.SECONDS)).length);
            for(int i=0;i<2;i++)live.audio(b,CaptionSettings.Channel.WHISPER,new byte[]{3});
            var cb2=callbacks.poll(2,TimeUnit.SECONDS);assertNotNull(cb2);assertEquals(1280,Objects.requireNonNull(sent.poll(2,TimeUnit.SECONDS)).length);
            cb1.accept(new XfyunRtasr.Event(XfyunRtasr.Kind.RESULT,1,false,"片段"));
            cb2.accept(new XfyunRtasr.Event(XfyunRtasr.Kind.RESULT,1,true,"耳语"));
            cb1.accept(new XfyunRtasr.Event(XfyunRtasr.Kind.RESULT,1,true,"定稿"));
            for(int i=0;i<80 && (live.lines().size()!=2||live.lines().stream().noneMatch(l->l.text().equals("定稿")));i++)Thread.sleep(15);
            var all=live.lines();assertEquals(2,all.size());
            assertTrue(all.stream().anyMatch(l->l.speaker().equals(a)&&l.text().equals("定稿")&&l.finalText()));
            assertTrue(all.stream().anyMatch(l->l.speaker().equals(b)&&l.channel()==CaptionSettings.Channel.WHISPER));
            LiveCaptions.Diagnostics stats=live.diagnostics();
            assertEquals(4,stats.inputFrames());
            assertEquals(2,stats.sentChunks());
            assertEquals(1,stats.partialResults());
            assertEquals(2,stats.finalResults());
            assertTrue(stats.firstTextMs()>=0);
            assertTrue(stats.handshakeMs()>=0);
            assertFalse(stats.toString().contains("定稿"));
            assertEquals(List.of("定稿","耳语"),live.screenLines().stream().map(LiveCaptions.Line::text).toList());
            for (int i=2; i<=6; i++) cb1.accept(new XfyunRtasr.Event(XfyunRtasr.Kind.RESULT,i,true,"句"+i));
            for(int i=0;i<80 && live.diagnostics().finalResults()<7;i++)Thread.sleep(15);
            assertEquals(List.of("句2","句3","句4","句5","句6"),live.screenLines().stream().map(LiveCaptions.Line::text).toList());
            assertEquals(2,live.lines().size(),"Bubbles still use one current line per player");
            live.mute(a,true);assertTrue(live.lines().stream().noneMatch(l->l.speaker().equals(a)));
            assertTrue(live.screenLines().isEmpty());
            live.pause(true);assertTrue(live.lines().isEmpty());
        }
    }
}
