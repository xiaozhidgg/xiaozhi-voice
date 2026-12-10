package com.xiaozhi.voice.client.caption;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** XFYun standard streaming transcription. No SDK or model shipped. */
final class XfyunRtasr {
    private static final String ENDPOINT = "wss://rtasr.xfyun.cn/v1/ws";
    private static final byte[] END = {123,34,101,110,100,34,58,116,114,117,101,125};
    static final int MAX_TEXT = 65536;
    enum Kind { STARTED, RESULT, ERROR, CLOSED }
    record Event(Kind kind, int segment, boolean finalText, String text) { }
    interface Channel {
        CompletableFuture<?> audio(byte[] bytes);
        CompletableFuture<?> finish();
        void abort();
    }
    interface Open { Channel connect(String appId, String key, Consumer<Event> onEvent); }

    static URI requestUri(String appId, String key, long seconds) {
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("MD5")
                    .digest((appId+seconds).getBytes(StandardCharsets.UTF_8)));
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            String sign = Base64.getEncoder().encodeToString(mac.doFinal(digest.getBytes(StandardCharsets.US_ASCII)));
            return URI.create(ENDPOINT+"?appid="+URLEncoder.encode(appId, StandardCharsets.UTF_8)+"&ts="+seconds
                    +"&signa="+URLEncoder.encode(sign,StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException("ASR signature unavailable"); }
    }

    static Event parse(String message) {
        JsonObject root=JsonParser.parseString(message).getAsJsonObject();
        String action=str(root,"action",""), code=str(root,"code","0");
        if (action.equals("error") || !code.equals("0"))
            return new Event(Kind.ERROR,0,false,code.matches("[0-9]{1,8}")?code:"");
        if (action.equals("started")) return new Event(Kind.STARTED,0,false,"");
        if (!action.equals("result")) return null;
        JsonElement data=root.get("data");
        if (data==null || data.isJsonNull()) return null;
        JsonObject nested=(data.isJsonPrimitive()?JsonParser.parseString(data.getAsString()):data).getAsJsonObject();
        JsonObject cn=nested.getAsJsonObject("cn");
        if (cn==null) return null;
        JsonObject st=cn.getAsJsonObject("st");
        if(st==null || !st.has("rt")) return null;
        var text=new StringBuilder();
        for(var sentence:st.getAsJsonArray("rt")) {
            var words=sentence.getAsJsonObject().getAsJsonArray("ws");
            if(words==null) continue;
            for(var word:words) {
                var choices=word.getAsJsonObject().getAsJsonArray("cw");
                if(choices!=null && !choices.isEmpty()) text.append(str(choices.get(0).getAsJsonObject(),"w",""));
                if(text.length()>300) break;
            }
            if(text.length()>300) break;
        }
        int id;
        try { id=Integer.parseInt(str(nested,"seg_id","0")); } catch(NumberFormatException ignored) { id=0; }
        String value=text.toString().replaceAll("[\\p{Cc}\\p{Cf}§]", " ").strip();
        if(value.length()>300) value=value.substring(0,value.offsetByCodePoints(0,Math.min(280,value.codePointCount(0,value.length()))))+"…";
        return new Event(Kind.RESULT,id,str(st,"type","1").equals("0"),value);
    }

    private static String str(JsonObject object,String key,String fallback) {
        var e=object.get(key); return e!=null && e.isJsonPrimitive()?e.getAsString():fallback;
    }

    static Open transport() {
        var http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
        return (app, key, event) -> {
            var listener=new WebSocket.Listener() {
                final StringBuilder text=new StringBuilder();
                @Override public void onOpen(WebSocket socket){socket.request(1);}
                @Override public java.util.concurrent.CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
                    if(text.length()+data.length()>MAX_TEXT) { socket.abort(); event.accept(new Event(Kind.ERROR,0,false,"")); return null; }
                    text.append(data);
                    if(last) {
                        try { Event parsed=parse(text.toString()); if(parsed!=null)event.accept(parsed); }
                        catch(RuntimeException malformed) { socket.abort(); event.accept(new Event(Kind.ERROR,0,false,"")); return null; }
                        finally {text.setLength(0);}
                    }
                    socket.request(1);return null;
                }
                @Override public java.util.concurrent.CompletionStage<?> onClose(WebSocket socket,int status,String ignored){
                    event.accept(new Event(Kind.CLOSED,0,false,""));return null;
                }
                @Override public void onError(WebSocket socket,Throwable ignored){event.accept(new Event(Kind.ERROR,0,false,""));}
            };
            var opening=http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(6))
                    .buildAsync(requestUri(app,key,Instant.now().getEpochSecond()),listener);
            opening.exceptionally(e -> {event.accept(new Event(Kind.ERROR,0,false,""));return null;});
            return new Channel() {
                public CompletableFuture<?> audio(byte[] bytes){return opening.thenCompose(s->s.sendBinary(ByteBuffer.wrap(bytes),true));}
                public CompletableFuture<?> finish(){return audio(END);}
                public void abort(){ opening.thenAccept(WebSocket::abort); opening.cancel(true); }
            };
        };
    }
}
