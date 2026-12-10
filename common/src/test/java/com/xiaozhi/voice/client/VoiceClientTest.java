package com.xiaozhi.voice.client;

import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.UdpCodec;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthAckPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpKeepAlivePacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpMicPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpSoundPacket;
import com.xiaozhi.voice.server.Crypto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 客户端 UDP 连接测试。
 *
 * <p>用一个**模拟服务端**（真实 DatagramSocket）验证连接、认证、收发、加密。
 * 不需要启动完整的 VoiceServer，聚焦客户端行为。
 */
class VoiceClientTest {

    private static final byte[] KEY = new byte[16];

    static {
        for (int i = 0; i < 16; i++) {
            KEY[i] = (byte) (i * 3 + 1);
        }
    }

    private MockServer server;
    private VoiceClient client;
    private final UUID playerId = UUID.randomUUID();

    @BeforeEach
    void setUp() throws IOException {
        server = new MockServer();
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (client != null) {
            client.disconnect();
        }
        server.stop();
    }

    @Test
    void connectSendsAuthAndBecomesConnected() throws Exception {
        client = new VoiceClient(playerId);
        client.connect(server.address(), KEY);

        // 服务端应收到明文认证包
        UdpAuthPacket auth = server.awaitAuth(2000);
        assertNotNull(auth, "服务端应收到认证包");
        assertEquals(playerId, auth.playerId());
        assertEquals(Protocol.VERSION, auth.protocolVersion());
        assertArrayEquals(KEY, auth.secret());

        server.replyAuthOk(auth.nonce());
        awaitState(client, VoiceClient.State.CONNECTED, 2000);
        assertTrue(client.isConnected());
    }

    @Test
    void ignoresWrongNonceAndNeverQueuesUnencryptedSound() throws Exception {
        client = new VoiceClient(playerId);
        client.connect(server.address(), KEY);
        UdpAuthPacket auth = server.awaitAuth(2000);
        assertNotNull(auth);
        server.replyAuthOk(auth.nonce() ^ 1L);
        Thread.sleep(80);
        assertEquals(VoiceClient.State.AUTHENTICATING, client.state());
        server.replyAuthOk(auth.nonce());
        awaitState(client, VoiceClient.State.CONNECTED, 2000);
        UUID speaker = UUID.randomUUID();
        server.sendPlain(new UdpSoundPacket(speaker,1,new byte[]{5},0,48,false,false));
        assertNull(awaitSound(client,150));
        server.sendSound(speaker,2,new byte[]{5},0,48);
        assertNotNull(awaitSound(client,2000));
    }

    @Test
    void failedAuthBecomesFailed() throws Exception {
        client = new VoiceClient(playerId);
        client.connect(server.address(), KEY);

        UdpAuthPacket auth = server.awaitAuth(2000);
        assertNotNull(auth);
        server.replyAuthFail("密钥无效", auth.nonce());

        awaitState(client, VoiceClient.State.FAILED, 2000);
        assertEquals("密钥无效", client.failureReason());
        assertFalse(client.isConnected());
    }

    @Test
    void receiveSoundPacket() throws Exception {
        client = connectSuccessfully();

        UUID speaker = UUID.randomUUID();
        byte[] audio = {1, 2, 3, 4};
        server.sendSound(speaker, 1, audio, 10F, 48F);

        UdpSoundPacket received = awaitSound(client, 2000);
        assertNotNull(received, "应收到音频包");
        assertEquals(speaker, received.speakerId());
        assertArrayEquals(audio, received.opusData());
        assertEquals(10F, received.distance(), 1e-3);
    }

    @Test
    void sendMicIncludesWhisperFlag() throws Exception {
        client = connectSuccessfully();

        byte[] audio = {9, 8, 7};
        client.sendMic(audio, true, false);

        UdpMicPacket mic = server.awaitMic(2000);
        assertNotNull(mic, "服务端应收到麦克风包");
        assertArrayEquals(audio, mic.opusData());
        assertTrue(mic.whisper(), "耳语标记应传递");
    }

    @Test
    void sendMicIgnoredWhenNotConnected() throws Exception {
        client = new VoiceClient(playerId);
        // 未连接直接发
        client.sendMic(new byte[]{1, 2, 3}, false, false);

        assertNull(server.awaitMic(500), "未连接时不应发包");
    }

    @Test
    void keepAliveIsSent() throws Exception {
        client = connectSuccessfully();

        client.sendKeepAlive();

        UdpKeepAlivePacket ka = server.awaitKeepAlive(2000);
        assertNotNull(ka, "服务端应收到保活包");
    }

    @Test
    void micSequenceIncrements() throws Exception {
        client = connectSuccessfully();

        client.sendMic(new byte[]{1}, false, false);
        client.sendMic(new byte[]{2}, false, false);
        client.sendMic(new byte[]{3}, false, false);

        UdpMicPacket m1 = server.awaitMic(2000);
        UdpMicPacket m2 = server.awaitMic(2000);
        UdpMicPacket m3 = server.awaitMic(2000);

        assertNotNull(m1);
        assertNotNull(m2);
        assertNotNull(m3);
        assertTrue(m1.sequence() < m2.sequence(), "序号应递增");
        assertTrue(m2.sequence() < m3.sequence(), "序号应递增");
    }

    @Test
    void tamperedSoundPacketIsDiscarded() throws Exception {
        client = connectSuccessfully();

        // 服务端用错误密钥加密（模拟被篡改/伪造）
        byte[] wrongKey = new byte[16];
        server.sendEncryptedWithKey(wrongKey, 5,
                UdpCodec.encode(new UdpSoundPacket(
                        UUID.randomUUID(), 1, new byte[]{1}, 1F, 1F, false, false)));

        assertNull(awaitSound(client, 800), "解密失败应丢弃，不应播放");
    }

    @Test
    void disconnectStopsReceiving() throws Exception {
        client = connectSuccessfully();
        client.disconnect();

        assertEquals(VoiceClient.State.DISCONNECTED, client.state());

        // 断开后发的包不应被收到
        server.sendSound(UUID.randomUUID(), 1, new byte[]{1}, 1F, 1F);
        assertNull(awaitSound(client, 500));
    }

    @Test
    void reconnectWorksAfterDisconnect() throws Exception {
        client = connectSuccessfully();
        client.disconnect();

        // 重新连接
        client.connect(server.address(), KEY);
        UdpAuthPacket auth = server.awaitAuth(2000);
        assertNotNull(auth, "重连应重新发认证");
        server.replyAuthOk(auth.nonce());
        awaitState(client, VoiceClient.State.CONNECTED, 2000);
    }

    // ── 辅助 ────────────────────────────────────────────────

    private VoiceClient connectSuccessfully() throws Exception {
        VoiceClient c = new VoiceClient(playerId);
        c.connect(server.address(), KEY);
        UdpAuthPacket auth = server.awaitAuth(2000);
        assertNotNull(auth);
        server.replyAuthOk(auth.nonce());
        awaitState(c, VoiceClient.State.CONNECTED, 2000);
        this.client = c;
        return c;
    }

    private static void awaitState(VoiceClient c, VoiceClient.State expected, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (c.state() == expected) {
                return;
            }
            Thread.sleep(10);
        }
        assertEquals(expected, c.state(), "状态未在超时内变为 " + expected);
    }

    private static UdpSoundPacket awaitSound(VoiceClient c, long timeoutMs)
            throws InterruptedException {
        java.util.concurrent.atomic.AtomicReference<UdpSoundPacket> ref =
                new java.util.concurrent.atomic.AtomicReference<>();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            c.drainIncoming(ref::set);
            if (ref.get() != null) {
                return ref.get();
            }
            Thread.sleep(10);
        }
        return null;
    }

    // ── 模拟服务端 ──────────────────────────────────────────

    /** 极简 UDP 服务端，只做测试需要的动作。 */
    private static final class MockServer {
        private DatagramSocket socket;
        private Thread thread;
        private volatile boolean running = true;
        // 用队列而非原子引用：重连测试需要拿到**新的**认证包，
        // 原子引用会立刻返回上一次的旧值，导致回错地址。
        private final java.util.concurrent.LinkedBlockingQueue<UdpAuthPacket> auths =
                new java.util.concurrent.LinkedBlockingQueue<>();
        private final java.util.concurrent.LinkedBlockingQueue<UdpMicPacket> mics =
                new java.util.concurrent.LinkedBlockingQueue<>();
        private final java.util.concurrent.LinkedBlockingQueue<UdpKeepAlivePacket> keepAlives =
                new java.util.concurrent.LinkedBlockingQueue<>();
        private volatile InetSocketAddress clientAddress;
        private final java.util.concurrent.atomic.AtomicInteger sendSeq =
                new java.util.concurrent.atomic.AtomicInteger(100);

        void start() throws IOException {
            socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            thread = new Thread(this::loop, "mock-voice-server");
            thread.setDaemon(true);
            thread.start();
        }

        InetSocketAddress address() {
            return new InetSocketAddress(InetAddress.getLoopbackAddress(), socket.getLocalPort());
        }

        void stop() {
            running = false;
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        }

        private void loop() {
            byte[] buf = new byte[4096];
            while (running) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    socket.receive(p);
                    byte[] data = java.util.Arrays.copyOf(p.getData(), p.getLength());
                    clientAddress = (InetSocketAddress) p.getSocketAddress();
                    handle(data);
                } catch (IOException e) {
                    if (running) {
                        return;
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }

        private void handle(byte[] data) {
            if (data.length < 2) {
                return;
            }
            if (data[0] == 0x00) {
                var packet = UdpCodec.decode(java.util.Arrays.copyOfRange(data, 1, data.length));
                if (packet instanceof UdpAuthPacket auth) {
                    auths.offer(auth);
                }
                return;
            }
            // 加密包
            long seq = 0;
            for (int i = 0; i < 8; i++) {
                seq = (seq << 8) | (data[1 + i] & 0xFFL);
            }
            try {
                byte[] payload = Crypto.decrypt(KEY, seq,
                        java.util.Arrays.copyOfRange(data, 9, data.length));
                var packet = UdpCodec.decode(payload);
                if (packet instanceof UdpMicPacket mic) {
                    mics.offer(mic);
                } else if (packet instanceof UdpKeepAlivePacket ka) {
                    keepAlives.offer(ka);
                }
            } catch (RuntimeException ignored) {
            }
        }

        UdpAuthPacket awaitAuth(long timeoutMs) throws InterruptedException {
            return auths.poll(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        UdpMicPacket awaitMic(long timeoutMs) throws InterruptedException {
            return mics.poll(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        UdpKeepAlivePacket awaitKeepAlive(long timeoutMs) throws InterruptedException {
            return keepAlives.poll(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        void replyAuthOk(long nonce) {
            sendPlain(UdpAuthAckPacket.ok(nonce));
        }

        void replyAuthFail(String reason, long nonce) {
            sendPlain(UdpAuthAckPacket.fail(reason, nonce));
        }

        private void sendPlain(com.xiaozhi.voice.protocol.UdpPacket packet) {
            byte[] payload = UdpCodec.encode(packet);
            byte[] datagram = new byte[payload.length + 1];
            datagram[0] = 0x00;
            System.arraycopy(payload, 0, datagram, 1, payload.length);
            sendRaw(datagram);
        }

        void sendSound(UUID speaker, int seq, byte[] audio, float dist, float maxDist) {
            sendEncrypted(KEY, sendSeq.incrementAndGet(),
                    UdpCodec.encode(new UdpSoundPacket(
                            speaker, seq, audio, dist, maxDist, false, false)));
        }

        void sendEncryptedWithKey(byte[] key, long seq, byte[] payload) {
            sendEncrypted(key, seq, payload);
        }

        private void sendEncrypted(byte[] key, long seq, byte[] payload) {
            byte[] cipher = Crypto.encrypt(key, seq, payload);
            byte[] datagram = new byte[9 + cipher.length];
            datagram[0] = 0x01;
            for (int i = 0; i < 8; i++) {
                datagram[1 + i] = (byte) (seq >>> (56 - i * 8));
            }
            System.arraycopy(cipher, 0, datagram, 9, cipher.length);
            sendRaw(datagram);
        }

        private void sendRaw(byte[] datagram) {
            InetSocketAddress to = clientAddress;
            if (to == null || socket.isClosed()) {
                return;
            }
            try {
                socket.send(new DatagramPacket(datagram, datagram.length, to));
            } catch (IOException ignored) {
            }
        }
    }
}
