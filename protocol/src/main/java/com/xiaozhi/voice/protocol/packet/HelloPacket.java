package com.xiaozhi.voice.protocol.packet;

import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;

/**
 * 客户端 → 服务端：握手。
 *
 * <p>客户端声明自己支持的协议版本。服务端据此判断能否互通——
 * 版本不一致时回 {@link ErrorPacket} 而非静默失败，否则玩家只会看到"没声音"。
 */
public record HelloPacket(
        int protocolVersion,
        String clientVersion,
        /** 客户端支持的能力位掩码，用于后续扩展时做能力协商。 */
        int capabilities
) implements McPacket {

    /** 能力位：支持群组。 */
    public static final int CAP_GROUPS = 1;
    /** 保留 v2 录音能力位；当前客户端没有录音功能，不声明该能力。 */
    public static final int CAP_RECORDING = 1 << 1;
    /** 能力位：支持 3D 空间音频。 */
    public static final int CAP_SPATIAL = 1 << 2;
    public static final int CAP_GROUP_INVITES = 1 << 3;
    public static final int CAP_GROUP_RANGE = 1 << 4;

    public static HelloPacket create(String clientVersion) {
        return new HelloPacket(
                Protocol.VERSION,
                clientVersion,
                CAP_GROUPS | CAP_SPATIAL | CAP_GROUP_INVITES | CAP_GROUP_RANGE);
    }

    @Override
    public String id() {
        return ID_HELLO;
    }

    @Override
    public int protocolVersion() {
        return protocolVersion;
    }

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeVarInt(protocolVersion);
        buf.writeString(clientVersion);
        buf.writeVarInt(capabilities);
    }

    public static HelloPacket decode(PacketBuffer buf) {
        return new HelloPacket(buf.readVarInt(), buf.readString(), buf.readVarInt());
    }

    public boolean supports(int capability) {
        return (capabilities & capability) != 0;
    }
}
