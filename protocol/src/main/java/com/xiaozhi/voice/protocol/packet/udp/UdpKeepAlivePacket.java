package com.xiaozhi.voice.protocol.packet.udp;

import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.UdpPacket;

/**
 * 双向：保活。
 *
 * <p>UDP 无连接，服务端只能靠定期收到包来判断客户端还在线。
 * 超过 {@code keep_alive * 3} 未收到即判定超时，释放该客户端的语音资源。
 */
public record UdpKeepAlivePacket(long timestamp) implements UdpPacket {

    @Override
    public int id() {
        return ID_KEEP_ALIVE;
    }

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeLong(timestamp);
    }

    public static UdpKeepAlivePacket decode(PacketBuffer buf) {
        return new UdpKeepAlivePacket(buf.readLong());
    }

    public static UdpKeepAlivePacket now() {
        return new UdpKeepAlivePacket(System.currentTimeMillis());
    }
}
