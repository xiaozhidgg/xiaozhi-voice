package com.xiaozhi.voice.protocol.packet.udp;

import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.ProtocolException;
import com.xiaozhi.voice.protocol.UdpPacket;

/** Encrypted diagnostic audio echoed only to its own authenticated connection. */
public record UdpLoopbackPacket(int sequence, long token, long sentNanos, byte[] opus) implements UdpPacket {
    @Override public int id() { return ID_LOOPBACK; }
    @Override public void encode(PacketBuffer b) {
        b.writeVarInt(sequence); b.writeLong(token); b.writeLong(sentNanos); b.writeByteArray(opus);
    }
    public static UdpLoopbackPacket decode(PacketBuffer b) {
        int seq = b.readVarInt(); long token = b.readLong(), sent = b.readLong(); byte[] opus = b.readByteArray();
        if (opus.length == 0 || opus.length > Protocol.DEFAULT_MTU) throw new ProtocolException("无效试听音频长度");
        return new UdpLoopbackPacket(seq, token, sent, opus);
    }
}
