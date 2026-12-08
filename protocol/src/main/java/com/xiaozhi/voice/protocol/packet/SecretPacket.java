package com.xiaozhi.voice.protocol.packet;

import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;

/**
 * 服务端 → 客户端：UDP 认证密钥。
 *
 * <p>走 MC 的加密 TCP 通道下发，UDP 通道本身不传输密钥——
 * 这样即使 UDP 明文被嗅探，攻击者也拿不到密钥伪造音频。
 *
 * <p>密钥一次性：认证成功后服务端即作废，重连要重新申请。
 */
public record SecretPacket(
        /** 16 字节 AES-128 密钥。 */
        byte[] secret
) implements McPacket {

    /** 密钥长度（AES-128）。 */
    public static final int SECRET_LENGTH = 16;

    public SecretPacket {
        if (secret != null && secret.length != SECRET_LENGTH) {
            throw new IllegalArgumentException(
                    "密钥长度必须为 " + SECRET_LENGTH + " 字节，实际 " + secret.length);
        }
    }

    @Override
    public String id() {
        return ID_SECRET;
    }

    @Override
    public int protocolVersion() {
        return Protocol.VERSION;
    }

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeByteArray(secret);
    }

    public static SecretPacket decode(PacketBuffer buf) {
        byte[] s = buf.readByteArray();
        if (s.length != SECRET_LENGTH) {
            throw new com.xiaozhi.voice.protocol.ProtocolException("密钥长度非法: " + s.length);
        }
        return new SecretPacket(s);
    }
}
