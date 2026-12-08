package com.xiaozhi.voice.protocol;

import com.xiaozhi.voice.protocol.packet.udp.UdpAuthAckPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpKeepAlivePacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpMicPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpSoundPacket;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** UDP 通道包编解码往返测试。 */
class UdpCodecTest {

    @Test
    void authRoundTrip() {
        UUID id = UUID.randomUUID();
        byte[] secret = new byte[16];
        java.util.Arrays.fill(secret, (byte) 0x5A);
        UdpAuthPacket p = new UdpAuthPacket(Protocol.VERSION, id, secret, 12345L);

        UdpAuthPacket decoded = (UdpAuthPacket) UdpCodec.decode(UdpCodec.encode(p));

        assertEquals(id, decoded.playerId());
        assertArrayEquals(secret, decoded.secret());
        assertEquals(12345L, decoded.nonce());
        assertEquals(Protocol.VERSION, decoded.protocolVersion());
    }

    @Test
    void authAckOkRoundTrip() {
        UdpAuthAckPacket decoded = (UdpAuthAckPacket) UdpCodec.decode(
                UdpCodec.encode(UdpAuthAckPacket.ok(999L)));

        assertTrue(decoded.success());
        assertEquals("", decoded.reason());
        assertEquals(999L, decoded.nonce());
    }

    @Test
    void authAckFailCarriesReason() {
        UdpAuthAckPacket decoded = (UdpAuthAckPacket) UdpCodec.decode(
                UdpCodec.encode(UdpAuthAckPacket.fail("密钥无效", 1L)));

        assertFalse(decoded.success());
        assertEquals("密钥无效", decoded.reason());
    }

    @Test
    void micRoundTrip() {
        byte[] audio = {1, 2, 3, 4, 5, -1};
        UdpMicPacket p = new UdpMicPacket(42, audio, true, false);
        UdpMicPacket decoded = (UdpMicPacket) UdpCodec.decode(UdpCodec.encode(p));

        assertEquals(42, decoded.sequence());
        assertArrayEquals(audio, decoded.opusData());
        assertTrue(decoded.whisper());
        assertFalse(decoded.groupOnly());
    }

    @Test
    void soundRoundTrip() {
        UUID speaker = UUID.randomUUID();
        byte[] audio = {9, 8, 7};
        UdpSoundPacket p = new UdpSoundPacket(
                speaker, 7, audio, 12.5F, 48.0F, false, true);

        UdpSoundPacket decoded = (UdpSoundPacket) UdpCodec.decode(UdpCodec.encode(p));

        assertEquals(speaker, decoded.speakerId());
        assertEquals(7, decoded.sequence());
        assertArrayEquals(audio, decoded.opusData());
        assertEquals(12.5F, decoded.distance(), 1e-4);
        assertEquals(48.0F, decoded.maxDistance(), 1e-4);
        assertFalse(decoded.fromGroup());
        assertTrue(decoded.whisper());
    }

    @Test
    void keepAliveRoundTrip() {
        long ts = System.currentTimeMillis();
        UdpKeepAlivePacket decoded = (UdpKeepAlivePacket) UdpCodec.decode(
                UdpCodec.encode(new UdpKeepAlivePacket(ts)));
        assertEquals(ts, decoded.timestamp());
    }

    @Test
    void peekIdReturnsCorrectId() {
        byte[] mic = UdpCodec.encode(new UdpMicPacket(1, new byte[]{1}, false, false));
        assertEquals(UdpPacket.ID_MIC, UdpCodec.peekId(mic));

        byte[] ka = UdpCodec.encode(UdpKeepAlivePacket.now());
        assertEquals(UdpPacket.ID_KEEP_ALIVE, UdpCodec.peekId(ka));
    }

    @Test
    void unknownIdThrows() {
        PacketBuffer buf = new PacketBuffer();
        buf.writeVarInt(999);
        assertThrows(ProtocolException.class, () -> UdpCodec.decode(buf.toByteArray()));
    }

    @Test
    void emptyDatagramThrows() {
        assertThrows(ProtocolException.class, () -> UdpCodec.decode(new byte[0]));
        assertThrows(ProtocolException.class, () -> UdpCodec.decode(null));
    }

    @Test
    void truncatedDatagramThrows() {
        byte[] full = UdpCodec.encode(new UdpSoundPacket(
                UUID.randomUUID(), 1, new byte[50], 1F, 2F, false, false));
        byte[] truncated = java.util.Arrays.copyOf(full, 10);
        assertThrows(ProtocolException.class, () -> UdpCodec.decode(truncated));
    }

    @Test
    void micPacketIsCompact() {
        // 一个典型 Opus 语音包约 100~300 字节，加上头部不应超过 320
        byte[] audio = new byte[200];
        byte[] datagram = UdpCodec.encode(new UdpMicPacket(9999, audio, false, false));
        assertTrue(datagram.length < 220,
                "UDP 包头开销应很小，实际总长 " + datagram.length);
    }
}
