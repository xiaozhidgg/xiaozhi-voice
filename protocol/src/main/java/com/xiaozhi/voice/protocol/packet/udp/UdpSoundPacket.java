package com.xiaozhi.voice.protocol.packet.udp;

import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.UdpPacket;

import java.util.UUID;

/**
 * 服务端 → 客户端：转发他人的语音。
 *
 * <p>关键设计：{@code distance} 由**服务端**算好后下发，客户端只按这个值做音量衰减。
 *
 * <p>这样做的好处是——服务端改 {@code max_voice_distance} 后立即生效，
 * 客户端不需要重连、也不需要知道别人的坐标（避免透视作弊）。
 */
public record UdpSoundPacket(
        UUID speakerId,
        int sequence,
        /** Opus 编码的音频数据。 */
        byte[] opusData,
        /** 说话者与本客户端的距离（方块）。群组模式下为 0，表示不衰减。 */
        float distance,
        /** 服务端给的可听距离上限，客户端用它做衰减曲线的分母。 */
        float maxDistance,
        /** 是否来自群组（无视距离）。 */
        boolean fromGroup,
        /** 说话者是否在耳语。 */
        boolean whisper
) implements UdpPacket {

    @Override
    public int id() {
        return ID_SOUND;
    }

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeUuid(speakerId);
        buf.writeVarInt(sequence);
        buf.writeFloat(distance);
        buf.writeFloat(maxDistance);
        buf.writeBoolean(fromGroup);
        buf.writeBoolean(whisper);
        buf.writeByteArray(opusData);
    }

    public static UdpSoundPacket decode(PacketBuffer buf) {
        UUID speaker = buf.readUuid();
        int seq = buf.readVarInt();
        float dist = buf.readFloat();
        float maxDist = buf.readFloat();
        boolean group = buf.readBoolean();
        boolean whisper = buf.readBoolean();
        byte[] data = buf.readByteArray();
        return new UdpSoundPacket(speaker, seq, data, dist, maxDist, group, whisper);
    }
}
