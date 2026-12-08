package com.xiaozhi.voice.protocol.packet.udp;

import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.UdpPacket;

/**
 * 客户端 → 服务端：麦克风音频。
 *
 * <p>{@code sequence} 单调递增，服务端据此：
 * <ul>
 *   <li>检测丢包与乱序（UDP 不保证顺序）</li>
 *   <li>拒绝重放的旧包（序号小于已处理的包直接丢弃）</li>
 * </ul>
 *
 * <p>{@code whisper} 标记耳语：服务端据此缩小转发范围。
 */
public record UdpMicPacket(
        int sequence,
        /** Opus 编码后的音频数据。 */
        byte[] opusData,
        boolean whisper,
        /** 群组模式：只发给群组成员，无视距离。 */
        boolean groupOnly
) implements UdpPacket {

    @Override
    public int id() {
        return ID_MIC;
    }

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeVarInt(sequence);
        buf.writeBoolean(whisper);
        buf.writeBoolean(groupOnly);
        buf.writeByteArray(opusData);
    }

    public static UdpMicPacket decode(PacketBuffer buf) {
        int seq = buf.readVarInt();
        boolean whisper = buf.readBoolean();
        boolean groupOnly = buf.readBoolean();
        byte[] data = buf.readByteArray();
        return new UdpMicPacket(seq, data, whisper, groupOnly);
    }
}
