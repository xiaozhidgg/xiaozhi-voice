package com.xiaozhi.voice.protocol.packet.udp;

import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.UdpPacket;

import java.util.UUID;

/**
 * 客户端 → 服务端：UDP 认证。
 *
 * <p>用 MC 通道下发的密钥认证，声明自己的 UUID。
 * 服务端据此把 UDP 端点与玩家账号绑定，后续音频包才能被信任。
 *
 * <p>为什么不带密钥就用不了：UDP 本身无连接，任何人都能往端口发包。
 * 没有密钥校验，攻击者可以伪造任意玩家的声音。
 */
public record UdpAuthPacket(
        int protocolVersion,
        UUID playerId,
        /** 16 字节密钥，来自 {@code SecretPacket}。 */
        byte[] secret,
        /** 客户端随机数，服务端在 AUTH_ACK 里回显，防重放。 */
        long nonce
) implements UdpPacket {

    @Override
    public int id() {
        return ID_AUTH;
    }

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeVarInt(protocolVersion);
        buf.writeUuid(playerId);
        buf.writeByteArray(secret);
        buf.writeLong(nonce);
    }

    public static UdpAuthPacket decode(PacketBuffer buf) {
        return new UdpAuthPacket(
                buf.readVarInt(), buf.readUuid(), buf.readByteArray(), buf.readLong());
    }
}
