package com.xiaozhi.voice.protocol;

import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import com.xiaozhi.voice.protocol.packet.HelloPacket;
import com.xiaozhi.voice.protocol.packet.PlayerStatePacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import com.xiaozhi.voice.protocol.data.PlayerVoiceState;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MC 通道包编解码往返测试。 */
class McCodecTest {

    @Test
    void helloRoundTrip() {
        assertEquals(2, Protocol.VERSION);
        assertFalse(Protocol.modVersion().isBlank());
        assertFalse(Protocol.modVersion().equals("dev"));
        HelloPacket p = HelloPacket.create(Protocol.modVersion());
        byte[] bytes = McCodec.encode(p);
        HelloPacket decoded = (HelloPacket) McCodec.decode(bytes);

        assertEquals(Protocol.VERSION, decoded.protocolVersion());
        assertEquals(Protocol.modVersion(), decoded.clientVersion());
        assertTrue(decoded.supports(HelloPacket.CAP_GROUPS));
        assertTrue(decoded.supports(HelloPacket.CAP_SPATIAL));
        assertFalse(decoded.supports(HelloPacket.CAP_RECORDING));
    }

    @Test
    void welcomeRoundTrip() {
        WelcomePacket p = new WelcomePacket(Protocol.VERSION, 24454, "voice.example.com", true);
        WelcomePacket decoded = (WelcomePacket) McCodec.decode(McCodec.encode(p));

        assertEquals(24454, decoded.voicePort());
        assertEquals("voice.example.com", decoded.voiceHost());
        assertTrue(decoded.requireClientMod());
    }

    @Test
    void secretRoundTrip() {
        byte[] secret = new byte[16];
        for (int i = 0; i < 16; i++) {
            secret[i] = (byte) i;
        }
        SecretPacket decoded = (SecretPacket) McCodec.decode(
                McCodec.encode(new SecretPacket(secret)));
        assertArrayEquals(secret, decoded.secret());
    }

    @Test
    void wrongSecretLengthRejected() {
        assertThrows(IllegalArgumentException.class, () -> new SecretPacket(new byte[15]));
        assertThrows(IllegalArgumentException.class, () -> new SecretPacket(new byte[17]));
    }

    @Test
    void configRoundTrip() {
        ConfigSnapshot snap = new ConfigSnapshot(
                Protocol.VERSION, 24454, "host", 48.0, 24.0, -1.0,
                "VOIP", 1275, true, true, 1000, false, false, true,
                "INVERSE", "VOICE_ACTIVITY");
        ConfigPacket decoded = (ConfigPacket) McCodec.decode(
                McCodec.encode(new ConfigPacket(snap)));

        assertEquals(snap, decoded.snapshot());
        // 新增的两个字段要能原样往返
        assertEquals("INVERSE", decoded.snapshot().attenuationModel());
        assertEquals("VOICE_ACTIVITY", decoded.snapshot().activationMode());
    }

    @Test
    void playerStateRoundTrip() {
        UUID id = UUID.randomUUID();
        PlayerVoiceState state = new PlayerVoiceState(true, false, true, "group-1");
        PlayerStatePacket decoded = (PlayerStatePacket) McCodec.decode(
                McCodec.encode(new PlayerStatePacket(id, state)));

        assertEquals(id, decoded.playerId());
        assertEquals(state, decoded.state());
    }

    @Test
    void playerStateWithNoGroup() {
        PlayerVoiceState state = PlayerVoiceState.DEFAULT;
        PlayerStatePacket decoded = (PlayerStatePacket) McCodec.decode(
                McCodec.encode(new PlayerStatePacket(UUID.randomUUID(), state)));

        assertNull(decoded.state().groupId(), "空群组应解为 null 而非空串");
    }

    @Test
    void errorRoundTrip() {
        ErrorPacket p = ErrorPacket.versionMismatch(2, 1);
        ErrorPacket decoded = (ErrorPacket) McCodec.decode(McCodec.encode(p));

        assertEquals(ErrorPacket.ErrorCode.VERSION_MISMATCH, decoded.code());
        assertTrue(decoded.message().contains("2"));
    }

    @Test
    void groupCreateRoundTrip() {
        GroupPacket p = GroupPacket.create("小队", "pw123", false);
        GroupPacket decoded = (GroupPacket) McCodec.decode(McCodec.encode(p));

        assertEquals(com.xiaozhi.voice.protocol.packet.GroupAction.CREATE, decoded.action());
        assertEquals("pw123", decoded.password());
        // CREATE 时 groupId 字段承载群组名（服务端据此创建，再生成真正的 ID）
        assertEquals("小队", decoded.groupId());
        assertNotNull(decoded.group(), "应携带 open 标记");
        assertFalse(decoded.group().open(), "传入 open=false 应被保留");
    }

    @Test
    void groupCreateOpenFlagIsPreserved() {
        GroupPacket p = GroupPacket.create("公开队", "", true);
        GroupPacket decoded = (GroupPacket) McCodec.decode(McCodec.encode(p));
        assertTrue(decoded.group().open());
    }

    @Test
    void groupWithMembersRoundTrip() {
        UUID owner = UUID.randomUUID();
        com.xiaozhi.voice.protocol.data.VoiceGroup group =
                new com.xiaozhi.voice.protocol.data.VoiceGroup(
                        "g1", "测试群", owner, true, java.util.List.of(owner, UUID.randomUUID()), false);
        GroupPacket decoded = (GroupPacket) McCodec.decode(
                McCodec.encode(GroupPacket.update(group)));

        assertEquals(group, decoded.group());
        assertEquals(2, decoded.group().members().size());
    }

    @Test
    void groupErrorIsDetected() {
        GroupPacket p = GroupPacket.error(com.xiaozhi.voice.protocol.packet.GroupAction.JOIN, "密码错误");
        GroupPacket decoded = (GroupPacket) McCodec.decode(McCodec.encode(p));

        assertTrue(decoded.isError());
        assertEquals("密码错误", decoded.error());
    }

    @Test
    void unknownIdThrows() {
        PacketBuffer buf = new PacketBuffer();
        buf.writeString("nonexistent_packet");
        assertThrows(ProtocolException.class, () -> McCodec.decode(buf.toByteArray()));
    }

    @Test
    void peekIdDoesNotConsume() {
        byte[] bytes = McCodec.encode(HelloPacket.create("1.0"));
        assertEquals(McPacket.ID_HELLO, McCodec.peekId(bytes));
        // peek 之后仍能完整解码
        assertEquals("1.0", ((HelloPacket) McCodec.decode(bytes)).clientVersion());
    }

    @Test
    void emptyPayloadThrows() {
        assertThrows(ProtocolException.class, () -> McCodec.decode(new byte[0]));
        assertThrows(ProtocolException.class, () -> McCodec.decode(null));
    }

    @Test
    void truncatedPayloadThrows() {
        byte[] full = McCodec.encode(HelloPacket.create("1.0"));
        byte[] truncated = java.util.Arrays.copyOf(full, full.length / 2);
        assertThrows(ProtocolException.class, () -> McCodec.decode(truncated));
    }
}
