package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.UdpCodec;
import com.xiaozhi.voice.protocol.UdpPacket;
import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthAckPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpKeepAlivePacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpMicPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpSoundPacket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 语音服务端到端测试。
 *
 * <p>真实的 UDP socket，走完整的认证 → 加密 → 转发链路。
 * 这是 P3 唯一能证明"真能跑"的测试。
 */
class VoiceServerE2ETest {

    private VoiceServer server;
    private ConfigStore config;
    private Authenticator authenticator;
    private PlayerStateManager states;
    private TestPlayerSource players;

    private DatagramSocket clientA;
    private DatagramSocket clientB;

    @BeforeEach
    void setUp() throws IOException {
        config = new ConfigStore();
        authenticator = new Authenticator();
        states = new PlayerStateManager();
        players = new TestPlayerSource();

        server = new VoiceServer(config, authenticator, states, players);
        // 用随机可用端口，避免测试之间抢端口
        config.set(ConfigKey.PORT, freePort());
        server.start();

        clientA = new DatagramSocket();
        clientB = new DatagramSocket();
        clientA.setSoTimeout(2000);
        clientB.setSoTimeout(2000);
    }

    @AfterEach
    void tearDown() {
        if (clientA != null) {
            clientA.close();
        }
        if (clientB != null) {
            clientB.close();
        }
        if (server != null) {
            server.stop();
        }
    }

    /** 找一个当前空闲的 UDP 端口。 */
    private static int freePort() throws IOException {
        try (DatagramSocket probe = new DatagramSocket(0)) {
            return probe.getLocalPort();
        }
    }

    // ── 认证 ────────────────────────────────────────────────

    @Test
    void successfulAuthentication() throws IOException {
        UUID id = UUID.randomUUID();
        players.add(id, 0, 64, 0);

        UdpAuthAckPacket ack = authenticate(clientA, id);

        assertTrue(ack.success(), "认证应成功，原因: " + ack.reason());
        assertEquals(1, server.sessionCount());
    }

    @Test
    void authenticationWithWrongSecretFails() throws IOException {
        UUID id = UUID.randomUUID();
        players.add(id, 0, 64, 0);
        authenticator.issueSecret(id);  // 签发但不给客户端

        UdpAuthPacket req = new UdpAuthPacket(
                Protocol.VERSION, id, new byte[16], 42L);
        UdpAuthAckPacket ack = sendAuth(clientA, req);

        assertFalse(ack.success());
        assertTrue(ack.reason().contains("密钥"));
        assertEquals(0, server.sessionCount());
    }

    @Test
    void authenticationWithWrongProtocolVersionFails() throws IOException {
        UUID id = UUID.randomUUID();
        players.add(id, 0, 64, 0);
        byte[] secret = authenticator.issueSecret(id);

        UdpAuthPacket req = new UdpAuthPacket(999, id, secret, 1L);
        UdpAuthAckPacket ack = sendAuth(clientA, req);

        assertFalse(ack.success());
        assertTrue(ack.reason().contains("版本"));
    }

    @Test
    void nonceIsEchoedBack() throws IOException {
        UUID id = UUID.randomUUID();
        players.add(id, 0, 64, 0);

        long nonce = 0xDEADBEEFL;
        byte[] secret = authenticator.issueSecret(id);
        UdpAuthAckPacket ack = sendAuth(clientA,
                new UdpAuthPacket(Protocol.VERSION, id, secret, nonce));

        assertEquals(nonce, ack.nonce(), "nonce 必须回显，否则客户端无法确认应答属于自己");
    }

    @Test
    void authenticatedClientReceivesEncryptedKeepAliveReplies() throws IOException {
        UUID id = UUID.randomUUID();
        players.add(id, 0, 64, 0);
        assertTrue(authenticate(clientA, id).success());
        byte[] key = authenticator.activeKey(id);
        for (long sequence = 1; sequence <= 2; sequence++) {
            UdpKeepAlivePacket ping = new UdpKeepAlivePacket(100 + sequence);
            sendEncrypted(clientA, key, sequence, UdpCodec.encode(ping));
            byte[] buf = new byte[256];
            DatagramPacket reply = new DatagramPacket(buf, buf.length);
            clientA.receive(reply);
            assertEquals(0x01, buf[0], "保活应答必须加密");
            long replySequence = java.nio.ByteBuffer.wrap(buf, 1, 8).getLong();
            assertEquals(Long.MIN_VALUE | sequence, replySequence, "双向序号分开且应答依次递增");
            byte[] cipher = java.util.Arrays.copyOfRange(buf, 9, reply.getLength());
            assertEquals(ping, UdpCodec.decode(Crypto.decrypt(key, replySequence, cipher)));
        }
    }

    @Test
    void authenticatedLoopbackReturnsAudioOnlyToItsOriginator() throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        players.add(a, 0, 64, 0);
        players.add(b, 2, 64, 0);
        assertTrue(authenticate(clientA, a).success());
        assertTrue(authenticate(clientB, b).success());
        var loop = new com.xiaozhi.voice.protocol.packet.udp.UdpLoopbackPacket(1, 123, 456, new byte[]{7,8,9});
        byte[] key = authenticator.activeKey(a);
        sendEncrypted(clientA, key, 1, UdpCodec.encode(loop));
        byte[] buf = new byte[256];
        var reply = new DatagramPacket(buf, buf.length);
        clientA.receive(reply);
        assertEquals(1, buf[0]);
        long replySequence = java.nio.ByteBuffer.wrap(buf, 1, 8).getLong();
        var echo = (com.xiaozhi.voice.protocol.packet.udp.UdpLoopbackPacket) UdpCodec.decode(Crypto.decrypt(key, replySequence,
                java.util.Arrays.copyOfRange(buf, 9, reply.getLength())));
        assertEquals(123, echo.token());
        assertEquals(456, echo.sentNanos());
        assertEquals(7, echo.opus()[0]);
        clientB.setSoTimeout(250);
        org.junit.jupiter.api.Assertions.assertThrows(java.net.SocketTimeoutException.class,
                () -> clientB.receive(new DatagramPacket(new byte[256], 256)));
    }

    // ── 音频转发 ────────────────────────────────────────────

    @Test
    void audioForwardedBetweenClosePlayers() throws Exception {
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        players.add(idA, 0, 64, 0);
        players.add(idB, 10, 64, 0);

        UdpAuthAckPacket ackA = authenticate(clientA, idA);
        UdpAuthAckPacket ackB = authenticate(clientB, idB);
        assertTrue(ackA.success() && ackB.success());

        byte[] audio = {1, 2, 3, 4, 5};
        sendMic(clientA, idA, 1, audio, false, false);

        UdpSoundPacket received = receiveSound(clientB, idB);
        assertNotNull(received, "距离 10 格应能收到音频");
        assertEquals(idA, received.speakerId());
        assertEquals(5, received.opusData().length);
        assertEquals(10.0F, received.distance(), 1.0F);
    }

    @Test
    void disabledGroupsNeverFallBackToProximity() throws IOException {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        players.add(a, 0, 64, 0);
        players.add(b, 2, 64, 0);
        assertTrue(authenticate(clientA, a).success());
        assertTrue(authenticate(clientB, b).success());
        states.setGroup(a, "team");
        states.setGroup(b, "team");
        sendMic(clientA, a, 1, new byte[]{1}, false, true);
        assertTrue(receiveSound(clientB, b).fromGroup());

        config.set(ConfigKey.ENABLE_GROUPS, false);
        sendMic(clientA, a, 2, new byte[]{2}, false, true);
        sendMic(clientA, a, 3, new byte[]{3}, false, false);
        assertNoAudio(); // 同组也暂停，不能只信任客户端标志。
        states.setGroup(b, null);
        sendMic(clientA, a, 4, new byte[]{4}, false, false);
        assertNoAudio(); // 附近非成员不能收到组内语音。
        states.setGroup(a, null);
        sendMic(clientA, a, 5, new byte[]{5}, false, true);
        assertNoAudio(); // 退组前在途的群组音频。
        sendMic(clientA, a, 6, new byte[]{6}, false, false);
        assertEquals(6, receiveSound(clientB, b).sequence());
    }

    @Test
    void broadcastCapClampsNearbyAndWhisperButNotGroupRange() throws IOException {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        players.add(a, 0, 64, 0);
        players.add(b, 10, 64, 0);
        assertTrue(authenticate(clientA, a).success());
        assertTrue(authenticate(clientB, b).success());
        config.set(ConfigKey.BROADCAST_RANGE, 9.0);
        sendMic(clientA, a, 1, new byte[]{1}, false, false);
        sendMic(clientA, a, 2, new byte[]{2}, true, false);
        assertNoAudio();
        config.set(ConfigKey.BROADCAST_RANGE, 10.0);
        sendMic(clientA, a, 3, new byte[]{3}, true, false);
        assertEquals(10F, receiveSound(clientB, b).maxDistance());
        config.set(ConfigKey.BROADCAST_RANGE, 100.0);
        sendMic(clientA, a, 4, new byte[]{4}, false, false);
        assertEquals(48F, receiveSound(clientB, b).maxDistance());
        config.set(ConfigKey.BROADCAST_RANGE, 0.0);
        states.setGroup(a, "team");
        states.setGroup(b, "team");
        sendMic(clientA, a, 5, new byte[]{5}, false, true);
        assertTrue(receiveSound(clientB, b).fromGroup());
    }

    @Test
    void mtuLimitsOpusPayloadWithoutMutingNormalVoiceWhenRecordingOff() throws IOException {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        players.add(a, 0, 64, 0);
        players.add(b, 2, 64, 0);
        assertTrue(authenticate(clientA, a).success());
        assertTrue(authenticate(clientB, b).success());
        config.set(ConfigKey.MTU_SIZE, 256);
        config.set(ConfigKey.ALLOW_RECORDING, false);
        sendMic(clientA, a, 1, new byte[257], false, false);
        sendMic(clientA, a, 2, new byte[0], false, false);
        assertNoAudio();
        sendMic(clientA, a, 3, new byte[256], false, false);
        assertEquals(256, receiveSound(clientB, b).opusData().length);
    }

    private void assertNoAudio() throws IOException {
        clientB.setSoTimeout(250);
        try {
            org.junit.jupiter.api.Assertions.assertThrows(java.net.SocketTimeoutException.class,
                    () -> clientB.receive(new DatagramPacket(new byte[4096], 4096)));
        } finally {
            clientB.setSoTimeout(2000);
        }
    }

    @Test
    void audioNotForwardedBeyondMaxDistance() throws Exception {
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        players.add(idA, 0, 64, 0);
        players.add(idB, 100, 64, 0);  // 超过默认 48 格

        authenticate(clientA, idA);
        authenticate(clientB, idB);

        sendMic(clientA, idA, 1, new byte[]{1, 2, 3}, false, false);

        assertEquals(null, receiveSound(clientB, idB), "超出距离不该收到音频");
    }

    @Test
    void distanceChangeTakesEffectImmediately() throws Exception {
        // 验证热重载：改配置后无需重启，下一包就按新值处理
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        players.add(idA, 0, 64, 0);
        players.add(idB, 30, 64, 0);

        authenticate(clientA, idA);
        authenticate(clientB, idB);

        // 默认 48 格：30 格可听
        sendMic(clientA, idA, 1, new byte[]{1}, false, false);
        assertNotNull(receiveSound(clientB, idB), "30 格内应可听");

        // 改成 20 格：立即失效
        config.set(ConfigKey.MAX_VOICE_DISTANCE, 20.0);

        sendMic(clientA, idA, 2, new byte[]{2}, false, false);
        assertEquals(null, receiveSound(clientB, idB), "改小距离后应立即听不到");
    }

    @Test
    void crossDimensionIsSilent() throws Exception {
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        players.add(idA, 0, 64, 0, "minecraft:overworld");
        players.add(idB, 0, 64, 0, "minecraft:the_nether");

        authenticate(clientA, idA);
        authenticate(clientB, idB);

        sendMic(clientA, idA, 1, new byte[]{1}, false, false);

        assertEquals(null, receiveSound(clientB, idB), "跨维度不该可听");
    }

    @Test
    void whisperNotHeardFromFar() throws Exception {
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        players.add(idA, 0, 64, 0);
        players.add(idB, 30, 64, 0);  // 在最大距离内，但超出耳语距离 24

        authenticate(clientA, idA);
        authenticate(clientB, idB);

        sendMic(clientA, idA, 1, new byte[]{1}, true, false);  // whisper=true

        assertEquals(null, receiveSound(clientB, idB), "耳语在 30 格外不该被听到");
    }

    @Test
    void replayIsRejected() throws Exception {
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        players.add(idA, 0, 64, 0);
        players.add(idB, 5, 64, 0);

        authenticate(clientA, idA);
        authenticate(clientB, idB);

        // 序号 5 的包
        sendMic(clientA, idA, 5, new byte[]{1}, false, false);
        assertNotNull(receiveSound(clientB, idB), "首个包应转发");

        // 重放序号 5（或更小）
        sendMic(clientA, idA, 5, new byte[]{1}, false, false);
        assertEquals(null, receiveSound(clientB, idB), "重放的旧序号应被拒绝");
    }

    @Test
    void unauthenticatedClientCannotSendAudio() throws Exception {
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        players.add(idA, 0, 64, 0);
        players.add(idB, 5, 64, 0);

        authenticate(clientB, idB);
        // A 不认证，直接发加密包（用任意密钥）
        sendRawEncrypted(clientA, idA, 1, new byte[]{1, 2, 3});

        assertEquals(null, receiveSound(clientB, idB), "未认证的客户端音频不该被转发");
    }

    // ── 辅助 ────────────────────────────────────────────────

    private UdpAuthAckPacket authenticate(DatagramSocket socket, UUID playerId)
            throws IOException {
        byte[] secret = authenticator.issueSecret(playerId);
        UdpAuthPacket req = new UdpAuthPacket(
                Protocol.VERSION, playerId, secret, System.nanoTime());
        return sendAuth(socket, req);
    }

    private UdpAuthAckPacket sendAuth(DatagramSocket socket, UdpAuthPacket req)
            throws IOException {
        byte[] payload = UdpCodec.encode(req);
        byte[] datagram = new byte[payload.length + 1];
        datagram[0] = 0x00;  // 明文标志
        System.arraycopy(payload, 0, datagram, 1, payload.length);

        socket.send(new DatagramPacket(datagram, datagram.length,
                InetAddress.getLoopbackAddress(), server.boundPort()));

        byte[] buf = new byte[4096];
        DatagramPacket response = new DatagramPacket(buf, buf.length);
        socket.receive(response);
        byte[] data = java.util.Arrays.copyOf(response.getData(), response.getLength());

        // ack 也是明文
        assertEquals(0x00, data[0], "认证应答应为明文");
        return (UdpAuthAckPacket) UdpCodec.decode(
                java.util.Arrays.copyOfRange(data, 1, data.length));
    }

    private void sendMic(DatagramSocket socket, UUID playerId, int seq,
                         byte[] audio, boolean whisper, boolean groupOnly)
            throws IOException {
        byte[] key = authenticator.activeKey(playerId);
        UdpMicPacket mic = new UdpMicPacket(seq, audio, whisper, groupOnly);
        sendEncrypted(socket, key, seq, UdpCodec.encode(mic));
    }

    private void sendRawEncrypted(DatagramSocket socket, UUID playerId, int seq,
                                  byte[] audio) throws IOException {
        // 用错误的密钥发，服务端应解不出来
        byte[] fakeKey = new byte[16];
        UdpMicPacket mic = new UdpMicPacket(seq, audio, false, false);
        sendEncrypted(socket, fakeKey, seq, UdpCodec.encode(mic));
    }

    private void sendEncrypted(DatagramSocket socket, byte[] key, long seq, byte[] payload)
            throws IOException {
        byte[] cipher = Crypto.encrypt(key, seq, payload);
        byte[] datagram = new byte[9 + cipher.length];
        datagram[0] = 0x01;
        for (int i = 0; i < 8; i++) {
            datagram[1 + i] = (byte) (seq >>> (56 - i * 8));
        }
        System.arraycopy(cipher, 0, datagram, 9, cipher.length);

        socket.send(new DatagramPacket(datagram, datagram.length,
                InetAddress.getLoopbackAddress(), server.boundPort()));
    }

    private UdpSoundPacket receiveSound(DatagramSocket socket, UUID playerId) {
        try {
            byte[] buf = new byte[4096];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            socket.receive(packet);

            byte[] data = java.util.Arrays.copyOf(packet.getData(), packet.getLength());
            if (data[0] != 0x01) {
                return null;
            }
            long seq = 0;
            for (int i = 0; i < 8; i++) {
                seq = (seq << 8) | (data[1 + i] & 0xFFL);
            }
            byte[] cipher = java.util.Arrays.copyOfRange(data, 9, data.length);
            byte[] key = authenticator.activeKey(playerId);
            byte[] payload = Crypto.decrypt(key, seq, cipher);

            UdpPacket decoded = UdpCodec.decode(payload);
            return decoded instanceof UdpSoundPacket s ? s : null;
        } catch (java.net.SocketTimeoutException e) {
            return null;  // 没收到
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
