package com.xiaozhi.voice.protocol.packet.udp;

import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.UdpPacket;

/**
 * 服务端 → 客户端：认证结果。
 *
 * <p>成功后客户端即可开始发送音频。
 * 失败时携带原因，客户端据此决定是重试还是提示用户。
 */
public record UdpAuthAckPacket(
        boolean success,
        /** 失败原因，成功时为空串。 */
        String reason,
        /** 回显客户端 nonce，防重放。 */
        long nonce
) implements UdpPacket {

    @Override
    public int id() {
        return ID_AUTH_ACK;
    }

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeBoolean(success);
        buf.writeString(reason);
        buf.writeLong(nonce);
    }

    public static UdpAuthAckPacket decode(PacketBuffer buf) {
        return new UdpAuthAckPacket(buf.readBoolean(), buf.readString(), buf.readLong());
    }

    public static UdpAuthAckPacket ok(long nonce) {
        return new UdpAuthAckPacket(true, "", nonce);
    }

    public static UdpAuthAckPacket fail(String reason, long nonce) {
        return new UdpAuthAckPacket(false, reason, nonce);
    }
}
