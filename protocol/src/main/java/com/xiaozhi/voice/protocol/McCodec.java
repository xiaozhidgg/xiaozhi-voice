package com.xiaozhi.voice.protocol;

import com.xiaozhi.voice.protocol.packet.AdminConfigPacket;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import com.xiaozhi.voice.protocol.packet.GroupRangePacket;
import com.xiaozhi.voice.protocol.packet.HelloPacket;
import com.xiaozhi.voice.protocol.packet.PlayerStatePacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;

/**
 * MC 通道包编解码。
 *
 * <p>格式：{@code [VarInt 字符串ID长度][ID][载荷]}。
 *
 * <p>为什么 MC 通道也用自带 ID 编码：各平台注册包的 API 不同
 * （Fabric 用 {@code ServerPlayNetworking}、Forge 用 {@code SimpleChannel}），
 * 但载荷格式必须一致才能跨加载器互通。这里统一编码，
 * 平台层只负责把 byte[] 塞进各自的包容器。
 */
public final class McCodec {

    private McCodec() {
    }

    public static byte[] encode(McPacket packet) {
        PacketBuffer buf = new PacketBuffer(128);
        buf.writeString(packet.id());
        packet.encode(buf);
        return buf.toByteArray();
    }

    /**
     * 解析 MC 通道包。
     *
     * @throws ProtocolException 数据损坏或 ID 未知
     */
    public static McPacket decode(byte[] payload) {
        if (payload == null || payload.length == 0) {
            throw new ProtocolException("空载荷");
        }
        PacketBuffer buf = PacketBuffer.wrap(payload);
        String id = buf.readString();
        return switch (id) {
            case McPacket.ID_HELLO -> HelloPacket.decode(buf);
            case McPacket.ID_WELCOME -> WelcomePacket.decode(buf);
            case McPacket.ID_CONFIG -> ConfigPacket.decode(buf);
            case McPacket.ID_ADMIN_CONFIG -> AdminConfigPacket.decode(buf);
            case McPacket.ID_SECRET -> SecretPacket.decode(buf);
            case McPacket.ID_PLAYER_STATE -> PlayerStatePacket.decode(buf);
            case McPacket.ID_GROUP -> GroupPacket.decode(buf);
            case McPacket.ID_GROUP_RANGE -> GroupRangePacket.decode(buf);
            case McPacket.ID_ERROR -> ErrorPacket.decode(buf);
            default -> throw new ProtocolException("未知的 MC 包 ID: " + id);
        };
    }

    /** 只读包 ID（用于快速分发）。 */
    public static String peekId(byte[] payload) {
        if (payload == null || payload.length == 0) {
            throw new ProtocolException("空载荷");
        }
        return PacketBuffer.wrap(payload).readString();
    }
}
