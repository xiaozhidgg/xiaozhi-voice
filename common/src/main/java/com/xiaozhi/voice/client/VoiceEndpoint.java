package com.xiaozhi.voice.client;

import com.xiaozhi.voice.protocol.data.ConfigKey;
import java.net.InetSocketAddress;

/** Caption/voice configuration never discovers public IPs via external services. */
public final class VoiceEndpoint {
    private VoiceEndpoint(){ }
    public static String checkHost(String value) { return (String)ConfigKey.VOICE_HOST.validate(value); }
    static InetSocketAddress primary(String advertised,InetSocketAddress game,int udpPort) {
        if (udpPort<1||udpPort>65535) return null;
        String host=checkHost(advertised);
        return host.isEmpty()?gameAddress(game,udpPort):new InetSocketAddress(host,udpPort);
    }
    static InetSocketAddress gameAddress(InetSocketAddress game,int udpPort) {
        if (game==null||udpPort<1||udpPort>65535)return null;
        return game.getAddress()==null?new InetSocketAddress(game.getHostString(),udpPort):new InetSocketAddress(game.getAddress(),udpPort);
    }
    static InetSocketAddress fallback(InetSocketAddress game,InetSocketAddress failed,int udpPort) {
        var candidate=gameAddress(game,udpPort);
        return candidate!=null&&!candidate.isUnresolved()&&!candidate.equals(failed)?candidate:null;
    }
    public static String numericIp(InetSocketAddress address) {
        return address==null||address.getAddress()==null?"":address.getAddress().getHostAddress();
    }
}
