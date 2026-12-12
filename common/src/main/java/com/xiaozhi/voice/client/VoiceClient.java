package com.xiaozhi.voice.client;

import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.ProtocolException;
import com.xiaozhi.voice.protocol.UdpCodec;
import com.xiaozhi.voice.protocol.UdpPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthAckPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpKeepAlivePacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpMicPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpLoopbackPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpSoundPacket;
import com.xiaozhi.voice.server.Crypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 客户端 UDP 语音连接。
 *
 * <p>线程模型：
 * <ul>
 *   <li><b>接收线程</b>：持续读 socket，解出的音频包放进 {@link #incoming} 队列</li>
 *   <li><b>主线程</b>：调用 {@link #drainIncoming} 取出音频包交给 OpenAL 播放</li>
 * </ul>
 *
 * <p>为什么要过队列：OpenAL 的调用必须在同一线程（客户端主线程），
 * 而收包在独立线程。直接在接收线程里播会导致 OpenAL 状态错乱。
 */
public class VoiceClient {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceClient.class);

    private static final int RECV_BUFFER = 4096;
    /** Timestamp bound prevents old audio building up when rendering stalls. */
    private static final int QUEUE_CAPACITY = 64;
    private static final long MAX_AUDIO_AGE_NANOS = 200_000_000L;
    private record ReceivedSound(UdpSoundPacket packet, long receivedAt) { }

    private static final byte FLAG_PLAIN = 0x00;
    private static final byte FLAG_ENCRYPTED = 0x01;

    /** 连接状态。 */
    public enum State {
        DISCONNECTED,
        /** 已发认证，等待服务端回应。 */
        AUTHENTICATING,
        CONNECTED,
        /** 认证失败或连接已失效。 */
        FAILED
    }

    private final UUID playerId;
    private final LinkedBlockingQueue<ReceivedSound> incoming =
            new LinkedBlockingQueue<>(QUEUE_CAPACITY);
    public record EchoFrame(UdpLoopbackPacket packet, long receivedNanos) { }
    private final LinkedBlockingQueue<EchoFrame> echoes = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
    private Runnable audioReady = () -> {};
    private final AtomicReference<State> state = new AtomicReference<>(State.DISCONNECTED);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong sendSequence = new AtomicLong(0);

    private volatile DatagramSocket socket;
    private volatile InetSocketAddress serverAddress;
    private volatile byte[] key;
    private Thread receiver;

    private volatile long lastReceiveTime;
    private volatile long authNonce;
    private final AtomicLong audioReceived = new AtomicLong();
    private final AtomicLong audioQueueDrops = new AtomicLong();
    private final AtomicLong staleAudioDrops = new AtomicLong();
    private final UdpSequenceObservation udpSequence = new UdpSequenceObservation();
    private volatile long keepAliveRtt = -1;
    private volatile long maxRttStep;

    public record AudioStats(long received, long queueDrops, int queued, long keepAliveRttMs,
                             long staleDrops, long estimatedSequenceGaps, long maxRttStepMs) {
        public static final AudioStats EMPTY = new AudioStats(0, 0, 0, -1, 0, 0, 0);
    }

    public AudioStats audioStats() {
        return new AudioStats(audioReceived.get(), audioQueueDrops.get(), incoming.size(), keepAliveRtt,
                staleAudioDrops.get(), udpSequence.unresolvedGaps(), maxRttStep);
    }
    /** 认证失败原因，供上层显示。 */
    private volatile String failureReason = "";

    public VoiceClient(UUID playerId) {
        this.playerId = playerId;
    }

    /** 在 connect 之前设置；只通知有新音频，接收线程不执行播放。 */
    void onAudioReady(Runnable callback) {
        audioReady = callback;
    }

    // ── 连接 ────────────────────────────────────────────────

    /**
     * 连接并认证。
     *
     * @param address 服务端语音地址
     * @param secret  从 {@code SecretPacket} 拿到的密钥
     * @throws IOException socket 打开失败
     */
    public synchronized void connect(InetSocketAddress address, byte[] secret) throws IOException {
        disconnect();
        this.serverAddress = address;
        this.key = secret;

        DatagramSocket s = new DatagramSocket();
        s.setReceiveBufferSize(1 << 18);
        this.socket = s;
        this.running.set(true);
        this.state.set(State.AUTHENTICATING);
        this.lastReceiveTime = System.currentTimeMillis();

        // 发认证
        authNonce = java.util.concurrent.ThreadLocalRandom.current().nextLong();
        UdpAuthPacket auth = new UdpAuthPacket(Protocol.VERSION, playerId, secret, authNonce);
        sendPlain(auth);

        receiver = new Thread(() -> receiveLoop(s), "xiaozhi-voice-udp-client");
        receiver.setDaemon(true);
        receiver.start();

        LOG.info("正在连接语音服务 {} ...", address);
    }

    /** 断开连接，释放 socket。 */
    public synchronized void disconnect() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        DatagramSocket s = socket;
        if (s != null && !s.isClosed()) {
            s.close();
        }
        socket = null;
        incoming.clear();
        echoes.clear();
        state.set(State.DISCONNECTED);
        LOG.info("语音连接已断开");
    }

    public State state() {
        return state.get();
    }

    public boolean isConnected() {
        return state.get() == State.CONNECTED;
    }

    public String failureReason() {
        return failureReason;
    }

    public InetSocketAddress serverAddress() {
        return serverAddress;
    }

    /** 距上次收到服务端包的时间（毫秒），用于断线检测。 */
    public long millisSinceLastReceive() {
        return System.currentTimeMillis() - lastReceiveTime;
    }

    // ── 接收 ────────────────────────────────────────────────

    private void receiveLoop(DatagramSocket source) {
        byte[] buffer = new byte[RECV_BUFFER];
        while (socket == source) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                source.receive(packet);
                if (!packet.getSocketAddress().equals(serverAddress)) continue;
                byte[] data = java.util.Arrays.copyOf(packet.getData(), packet.getLength());
                // 即使复用同一个 VoiceClient 重连，旧线程也不能修改新会话的队列或认证状态。
                synchronized (this) {
                    if (socket != source) return;
                    if (!handleDatagram(data)) continue;
                }
                // 在锁外通知；调度器即便失效也不影响入队或 tick 兜底。
                audioReady.run();
            } catch (IOException e) {
                if (running.get()) {
                    LOG.debug("接收失败: {}", e.getMessage());
                }
            } catch (RuntimeException e) {
                LOG.debug("处理包失败: {}", e.getMessage());
            }
        }
    }

    private boolean handleDatagram(byte[] data) {
        if (data.length < 2) {
            return false;
        }
        byte flag = data[0];
        UdpPacket packet;
        if (flag == FLAG_PLAIN) {
            packet = UdpCodec.decode(
                    java.util.Arrays.copyOfRange(data, 1, data.length));
        } else if (flag == FLAG_ENCRYPTED) {
            if (data.length < 9 || key == null) {
                return false;
            }
            long seq = readLong(data, 1);
            byte[] cipher = java.util.Arrays.copyOfRange(data, 9, data.length);
            try {
                packet = UdpCodec.decode(Crypto.decrypt(key, seq, cipher));
                udpSequence.received(seq);
            } catch (ProtocolException e) {
                // 解密失败（密钥不对或包被篡改），丢弃
                return false;
            }
        } else {
            return false;
        }

        if (flag == FLAG_PLAIN) {
            // Only the nonce-matched ACK is accepted unencrypted. Caption audio comes from encrypted packets only.
            if (packet instanceof UdpAuthAckPacket ack && state.get() == State.AUTHENTICATING && ack.nonce() == authNonce) {
                lastReceiveTime = System.currentTimeMillis();
                handleAuthAck(ack);
            }
            return false;
        }
        if (state.get() != State.CONNECTED) return false;
        lastReceiveTime = System.currentTimeMillis();

        if (packet instanceof UdpSoundPacket sound) {
            audioReceived.incrementAndGet();
            // 队列满时丢弃最旧的包——语音场景下新数据比旧数据重要
            var frame = new ReceivedSound(sound, System.nanoTime());
            if (!incoming.offer(frame)) {
                if (incoming.poll() != null) audioQueueDrops.incrementAndGet();
                if (!incoming.offer(frame)) { audioQueueDrops.incrementAndGet(); return false; }
            }
            return true;
        } else if (packet instanceof UdpLoopbackPacket echo) {
            var frame = new EchoFrame(echo, System.nanoTime());
            if (echoes.offer(frame)) return true;
            echoes.poll();
            return echoes.offer(frame);
        } else if (packet instanceof UdpKeepAlivePacket ping) {
            long sample = lastReceiveTime - ping.timestamp();
            if (sample >= 0 && sample < 60_000) {
                if (keepAliveRtt >= 0) maxRttStep = Math.max(maxRttStep, Math.abs(sample - keepAliveRtt));
                keepAliveRtt = sample;
            }
        }
        return false;
    }

    private void handleAuthAck(UdpAuthAckPacket ack) {
        if (ack.success()) {
            state.set(State.CONNECTED);
            LOG.info("语音连接已建立");
        } else {
            failureReason = ack.reason();
            LOG.warn("语音认证失败: {}", ack.reason());
            // 先清理资源再设状态：disconnect() 内部会把状态置为 DISCONNECTED，
            // 放在后面才能保留 FAILED，让上层知道"是失败而非正常断开"。
            disconnect();
            state.set(State.FAILED);
        }
    }

    private static long readLong(byte[] data, int offset) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (data[offset + i] & 0xFFL);
        }
        return v;
    }

    /**
     * 按调用时的队列长度限制本批工作量，不追赶并发到达的新包。
     *
     * <p>必须在客户端主线程调用（OpenAL 的线程约束）。
     *
     * @param consumer 每个音频包的处理逻辑
     * @return 处理的包数
     */
    public int drainIncoming(java.util.function.Consumer<UdpSoundPacket> consumer) {
        int count = 0;
        ReceivedSound p;
        for (int left = incoming.size(); left > 0 && (p = incoming.poll()) != null; left--) {
            if (System.nanoTime() - p.receivedAt() > MAX_AUDIO_AGE_NANOS) {
                staleAudioDrops.incrementAndGet();
                continue;
            }
            consumer.accept(p.packet());
            count++;
        }
        return count;
    }

    // ── 发送 ────────────────────────────────────────────────

    /** 发送麦克风音频。未连接时静默忽略。 */
    public void sendMic(byte[] opus, boolean whisper, boolean groupOnly) {
        if (!isConnected() || opus == null || opus.length == 0) {
            return;
        }
        long seq = sendSequence.incrementAndGet();
        sendEncrypted(new UdpMicPacket((int) (seq & 0x7FFFFFFF), opus, whisper, groupOnly), seq);
    }

    public void sendLoopback(byte[] opus, long token) {
        if (!isConnected() || opus.length == 0 || opus.length > 1275) return;
        long seq = sendSequence.incrementAndGet();
        sendEncrypted(new UdpLoopbackPacket((int)(seq & 0x7FFFFFFF), token, System.nanoTime(), opus), seq);
    }

    public void drainLoopback(java.util.function.Consumer<EchoFrame> consumer) {
        EchoFrame frame;
        for (int left = echoes.size(); left > 0 && (frame = echoes.poll()) != null; left--) {
            if (System.nanoTime() - frame.receivedNanos() <= MAX_AUDIO_AGE_NANOS) consumer.accept(frame);
        }
    }

    /** 发送保活。由主线程定时调用。 */
    public void sendKeepAlive() {
        if (!isConnected()) {
            return;
        }
        long seq = sendSequence.incrementAndGet();
        sendEncrypted(UdpKeepAlivePacket.now(), seq);
    }

    private void sendPlain(UdpPacket packet) {
        byte[] payload = UdpCodec.encode(packet);
        byte[] datagram = new byte[payload.length + 1];
        datagram[0] = FLAG_PLAIN;
        System.arraycopy(payload, 0, datagram, 1, payload.length);
        sendRaw(datagram);
    }

    private void sendEncrypted(UdpPacket packet, long seq) {
        DatagramSocket s = socket;
        if (s == null || key == null || s.isClosed() || serverAddress == null) {
            return;
        }
        byte[] payload = UdpCodec.encode(packet);
        byte[] cipher = Crypto.encrypt(key, seq, payload);

        byte[] datagram = new byte[9 + cipher.length];
        datagram[0] = FLAG_ENCRYPTED;
        for (int i = 0; i < 8; i++) {
            datagram[1 + i] = (byte) (seq >>> (56 - i * 8));
        }
        System.arraycopy(cipher, 0, datagram, 9, cipher.length);
        sendRaw(datagram);
    }

    private void sendRaw(byte[] datagram) {
        DatagramSocket s = socket;
        InetSocketAddress addr = serverAddress;
        if (s == null || addr == null || s.isClosed()) {
            return;
        }
        try {
            s.send(new DatagramPacket(datagram, datagram.length, addr));
        } catch (IOException e) {
            if (running.get()) {
                LOG.debug("发送失败: {}", e.getMessage());
            }
        }
    }
}
