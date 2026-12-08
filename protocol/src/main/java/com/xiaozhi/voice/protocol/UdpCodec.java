package com.xiaozhi.voice.protocol;

import com.xiaozhi.voice.protocol.packet.udp.UdpAuthAckPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpKeepAlivePacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpMicPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpSoundPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpLoopbackPacket;

/**
 * UDP 包编解码。
 *
 * <p>数据报格式：{@code [VarInt 包ID][载荷]}。
 *
 * <p>UDP 没有内建的包类型信息，必须自己在头部写 ID。
 * 用 VarInt 而非固定 1 字节，是为了将来包类型超过 127 时不破坏兼容。
 */
public final class UdpCodec {

    private UdpCodec() {
    }

    /** 序列化为可直接发送的数据报。 */
    public static byte[] encode(UdpPacket packet) {
        PacketBuffer buf = new PacketBuffer(64);
        buf.writeVarInt(packet.id());
        packet.encode(buf);
        return buf.toByteArray();
    }

    /**
     * 从数据报解析包。
     *
     * @throws ProtocolException 数据损坏或 ID 未知
     */
    public static UdpPacket decode(byte[] datagram) {
        if (datagram == null || datagram.length == 0) {
            throw new ProtocolException("空数据报");
        }
        PacketBuffer buf = PacketBuffer.wrap(datagram);
        int id = buf.readVarInt();
        return switch (id) {
            case UdpPacket.ID_AUTH -> UdpAuthPacket.decode(buf);
            case UdpPacket.ID_AUTH_ACK -> UdpAuthAckPacket.decode(buf);
            case UdpPacket.ID_KEEP_ALIVE -> UdpKeepAlivePacket.decode(buf);
            case UdpPacket.ID_MIC -> UdpMicPacket.decode(buf);
            case UdpPacket.ID_SOUND -> UdpSoundPacket.decode(buf);
            case UdpPacket.ID_LOOPBACK -> UdpLoopbackPacket.decode(buf);
            default -> throw new ProtocolException("未知的 UDP 包 ID: " + id);
        };
    }

    /** 只读包 ID，不解析载荷（用于快速分发）。 */
    public static int peekId(byte[] datagram) {
        if (datagram == null || datagram.length == 0) {
            throw new ProtocolException("空数据报");
        }
        return PacketBuffer.wrap(datagram).readVarInt();
    }
}
