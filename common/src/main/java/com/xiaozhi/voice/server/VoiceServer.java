package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.ProtocolException;
import com.xiaozhi.voice.protocol.UdpCodec;
import com.xiaozhi.voice.protocol.UdpPacket;
import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.data.PlayerVoiceState;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthAckPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpAuthPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpKeepAlivePacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpMicPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpLoopbackPacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpSoundPacket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * UDP 语音服务。
 *
 * <p>数据报格式：
 * <pre>
 *   明文（仅认证）：[0x00][UdpCodec 编码的包]
 *   加密（其余）：  [0x01][seq:long][AES-GCM 密文]
 * </pre>
 *
 * <p>为什么认证包不加密：此时双方还没有共享密钥，没法加密。
 * 认证包里带的密钥本身已经在 MC 的加密 TCP 通道里传过，UDP 再明文传一次
 * 没有额外风险，但认证成功后所有音频都必须加密。
 *
 * <p>为什么每个听者单独加密：每人的密钥不同，无法"加密一次群发"。
 * 代价是说话者数 × 听者数 次 AES，但语音包只有 ~200 字节，
 * GCM 每秒几千次对现代 CPU 无压力。
 */
public class VoiceServer {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceServer.class);

    /** 单个数据报最大接收长度。Opus 上限 1275 + 头部，留余量。 */
    private static final int RECV_BUFFER = 4096;
    /** socket 接收缓冲区，调大以减少突发时的丢包。 */
    private static final int SOCKET_RECV_BUFFER = 1 << 20;

    private static final byte FLAG_PLAIN = 0x00;
    private static final byte FLAG_ENCRYPTED = 0x01;

    private final ConfigStore config;
    private final Authenticator authenticator;
    private final PlayerStateManager states;
    private final PlayerSource players;
    private final java.util.function.ToIntFunction<String> groupRange;

    private final Map<UUID, ServerSession> sessions = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private DatagramSocket socket;
    private ExecutorService worker;
    private Thread receiver;
    private volatile int boundPort;

    public VoiceServer(ConfigStore config, Authenticator authenticator,
                       PlayerStateManager states, PlayerSource players) {
        this(config, authenticator, states, players, groupId -> 0);
    }

    public VoiceServer(ConfigStore config, Authenticator authenticator, PlayerStateManager states,
                       PlayerSource players, java.util.function.ToIntFunction<String> groupRange) {
        this.groupRange = groupRange;
        this.config = config;
        this.authenticator = authenticator;
        this.states = states;
        this.players = players;
    }

    // ── 生命周期 ────────────────────────────────────────────

    /**
     * 启动服务。
     *
     * @throws IOException 端口被占用或绑定失败
     */
    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }

        int port = config.getInt(ConfigKey.PORT);
        String bind = config.getString(ConfigKey.BIND_ADDRESS);

        socket = new DatagramSocket(null);
        socket.setReuseAddress(true);
        socket.setReceiveBufferSize(SOCKET_RECV_BUFFER);
        socket.bind(bind.isEmpty()
                ? new InetSocketAddress(port)
                : new InetSocketAddress(bind, port));
        boundPort = socket.getLocalPort();

        worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "xiaozhi-voice-udp-worker");
            t.setDaemon(true);
            return t;
        });

        receiver = new Thread(this::receiveLoop, "xiaozhi-voice-udp-recv");
        receiver.setDaemon(true);
        receiver.start();

        LOG.info("语音服务已启动，监听 UDP {}", boundPort);
    }

    /** 停止服务并释放端口。 */
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        if (worker != null) {
            worker.shutdownNow();
        }
        sessions.values().forEach(s -> authenticator.revoke(s.playerId()));
        sessions.clear();
        LOG.info("语音服务已停止");
    }

    public boolean isRunning() {
        return running.get();
    }

    /** 实际绑定的端口（{@code port=0} 时由系统分配）。 */
    public int boundPort() {
        return boundPort;
    }

    public int sessionCount() {
        return sessions.size();
    }

    // ── 接收 ────────────────────────────────────────────────

    private void receiveLoop() {
        byte[] buffer = new byte[RECV_BUFFER];
        while (running.get()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                // 拷一份，避免下一轮 receive 覆盖
                byte[] data = java.util.Arrays.copyOf(packet.getData(), packet.getLength());
                SocketAddress from = packet.getSocketAddress();
                worker.execute(() -> handleDatagram(data, from));
            } catch (IOException e) {
                if (running.get()) {
                    LOG.warn("接收 UDP 包失败", e);
                }
                // 关闭时 socket.receive 会抛异常，属正常退出
            } catch (RuntimeException e) {
                LOG.warn("处理 UDP 包失败", e);
            }
        }
    }

    private void handleDatagram(byte[] data, SocketAddress from) {
        if (data.length < 2) {
            return;
        }
        byte flag = data[0];
        try {
            if (flag == FLAG_PLAIN) {
                byte[] payload = java.util.Arrays.copyOfRange(data, 1, data.length);
                handlePlain(UdpCodec.decode(payload), from);
            } else if (flag == FLAG_ENCRYPTED) {
                handleEncrypted(data, from);
            }
        } catch (ProtocolException e) {
            // 损坏或伪造的包，静默丢弃即可，不刷日志（可能被大量发送）
        }
    }

    /** 明文包：只可能是认证。 */
    private void handlePlain(UdpPacket packet, SocketAddress from) {
        if (packet instanceof UdpAuthPacket auth) {
            handleAuth(auth, from);
        }
        // 其他包在明文状态下不接受
    }

    /** 加密包：认证 + 音频 + 保活。 */
    private void handleEncrypted(byte[] data, SocketAddress from) {
        if (data.length < 9) {
            return;
        }
        long seq = readLong(data, 1);
        if (seq < 0) {
            // 最高位保留给服务端发出的包。同一会话密钥下双向 IV 必须不同。
            return;
        }
        byte[] cipher = java.util.Arrays.copyOfRange(data, 9, data.length);
        byte[] payload = null;
        ServerSession session = null;

        // 找出这个地址对应的会话。会话数很少（几十），线性扫描足够。
        for (ServerSession s : sessions.values()) {
            if (!s.address().equals(from)) {
                continue;
            }
            try {
                payload = Crypto.decrypt(s.key(), seq, cipher);
                session = s;
                break;
            } catch (ProtocolException ignored) {
                // 密钥不匹配，继续找下一个
            }
        }
        if (session == null || payload == null) {
            return;
        }

        UdpPacket packet = UdpCodec.decode(payload);
        session.touch();

        if (packet instanceof UdpMicPacket mic) {
            handleMic(session, mic);
        } else if (packet instanceof UdpLoopbackPacket echo) {
            if (session.acceptSequence(echo.sequence()) && echo.opus().length <= config.getInt(ConfigKey.MTU_SIZE)) {
                sendEncrypted(session, echo);
            }
        } else if (packet instanceof UdpKeepAlivePacket keepAlive) {
            // 空闲时客户端也必须收到加密回包，否则会把在线服务端当成已断线。
            sendEncrypted(session, keepAlive);
        }
    }

    private static long readLong(byte[] data, int offset) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (data[offset + i] & 0xFFL);
        }
        return v;
    }

    // ── 认证 ────────────────────────────────────────────────

    private void handleAuth(UdpAuthPacket auth, SocketAddress from) {
        UUID playerId = auth.playerId();

        if (auth.protocolVersion() != Protocol.VERSION) {
            sendPlain(UdpAuthAckPacket.fail(
                    "协议版本不兼容", auth.nonce()), from);
            return;
        }

        if (!authenticator.verify(playerId, auth.secret())) {
            sendPlain(UdpAuthAckPacket.fail("密钥无效或已过期", auth.nonce()), from);
            return;
        }

        byte[] key = authenticator.activeKey(playerId);
        if (key == null) {
            sendPlain(UdpAuthAckPacket.fail("密钥已失效", auth.nonce()), from);
            return;
        }

        // 同一玩家重连：替换旧会话
        ServerSession old = sessions.remove(playerId);
        if (old != null) {
            LOG.debug("玩家 {} 重连，替换旧会话", playerId);
        }

        ServerSession session = new ServerSession(playerId, from, key,
                config.getInt(ConfigKey.KEEP_ALIVE), System.currentTimeMillis());
        sessions.put(playerId, session);

        sendPlain(UdpAuthAckPacket.ok(auth.nonce()), from);
        LOG.info("玩家 {} 通过 UDP 认证（共 {} 个会话）", playerId, sessions.size());
    }

    // ── 音频转发 ────────────────────────────────────────────

    private void handleMic(ServerSession session, UdpMicPacket mic) {
        // 序号防重放
        if (!session.acceptSequence(mic.sequence()) || mic.opusData().length == 0
                || mic.opusData().length > config.getInt(ConfigKey.MTU_SIZE)) {
            return;
        }

        PlayerView speaker = players.byId(session.playerId());
        if (speaker == null || !speaker.isOnline()) {
            return;
        }

        PlayerVoiceState speakerState = states.get(session.playerId());

        // 服务端组籍和在途群组标志均须尊重。关闭群组或已退组时丢弃，不降级为附近广播。
        String groupId = speakerState.groupId();
        boolean groupOnly = groupId != null || mic.groupOnly();
        if (groupOnly && (groupId == null || !config.getBoolean(ConfigKey.ENABLE_GROUPS))) return;

        boolean whisper = mic.whisper() || speakerState.whispering();
        int range = groupOnly ? groupRange.applyAsInt(groupId) : 0;
        double maxDistance = ConfigSnapshot.effectiveBroadcastRange(
                config.getDouble(ConfigKey.MAX_VOICE_DISTANCE), config.getDouble(ConfigKey.BROADCAST_RANGE));
        if (!groupOnly && maxDistance <= 0) return;
        double whisperDistance = config.getDouble(ConfigKey.WHISPER_DISTANCE);
        boolean spectatorInteraction = config.getBoolean(ConfigKey.SPECTATOR_INTERACTION);

        Collection<PlayerView> listeners = players.onlinePlayers();
        for (PlayerView listener : listeners) {
            if (listener.uuid().equals(session.playerId())) {
                continue;
            }
            ServerSession listenerSession = sessions.get(listener.uuid());
            if (listenerSession == null) {
                continue;  // 对方没装客户端或未连语音
            }
            PlayerVoiceState listenerState = states.get(listener.uuid());

            DistanceFilter.Decision decision = DistanceFilter.decide(
                    speaker, listener, speakerState, listenerState,
                    whisper, groupOnly, maxDistance, whisperDistance, spectatorInteraction, range);

            if (!decision.send()) {
                continue;
            }

            UdpSoundPacket sound = new UdpSoundPacket(
                    session.playerId(),
                    mic.sequence(),
                    mic.opusData(),
                    decision.distance(),
                    (float) (groupOnly ? range : whisper ? Math.min(whisperDistance, maxDistance) : maxDistance),
                    groupOnly,
                    whisper);

            sendEncrypted(listenerSession, sound);
        }
    }

    // ── 发送 ────────────────────────────────────────────────

    private void sendPlain(UdpPacket packet, SocketAddress to) {
        byte[] payload = UdpCodec.encode(packet);
        byte[] datagram = new byte[payload.length + 1];
        datagram[0] = FLAG_PLAIN;
        System.arraycopy(payload, 0, datagram, 1, payload.length);
        sendRaw(datagram, to);
    }

    private void sendEncrypted(ServerSession session, UdpPacket packet) {
        // 协议已按完整 64 位序号编解码：用最高位区分方向，无需改包格式。
        long seq = Long.MIN_VALUE | session.nextSendSequence();
        byte[] payload = UdpCodec.encode(packet);
        byte[] cipher = Crypto.encrypt(session.key(), seq, payload);

        byte[] datagram = new byte[9 + cipher.length];
        datagram[0] = FLAG_ENCRYPTED;
        for (int i = 0; i < 8; i++) {
            datagram[1 + i] = (byte) (seq >>> (56 - i * 8));
        }
        System.arraycopy(cipher, 0, datagram, 9, cipher.length);

        sendRaw(datagram, session.address());
    }

    private void sendRaw(byte[] datagram, SocketAddress to) {
        if (socket == null || socket.isClosed()) {
            return;
        }
        try {
            socket.send(new DatagramPacket(datagram, datagram.length, to));
        } catch (IOException e) {
            if (running.get()) {
                LOG.debug("发送 UDP 包失败: {}", e.getMessage());
            }
        }
    }

    // ── 维护 ────────────────────────────────────────────────

    /**
     * 定期维护：清理超时会话与过期密钥。
     *
     * <p>由平台层每 tick 调用一次（内部无限流，调用频率高也不影响）。
     */
    public void tick() {
        if (!running.get()) {
            return;
        }
        int keepAlive = config.getInt(ConfigKey.KEEP_ALIVE);
        long now = System.currentTimeMillis();
        sessions.forEach((id, session) -> {
            if (session.timedOut(now, keepAlive) && sessions.remove(id, session)) {
                authenticator.expireSession(id, session.key());
                LOG.info("玩家 {} 语音超时，已断开", id);
            }
        });

        authenticator.sweepExpired();
    }

    /** 玩家离开服务器时调用。 */
    public void onPlayerLeave(UUID playerId) {
        ServerSession s = sessions.remove(playerId);
        if (s != null) {
            LOG.debug("玩家 {} 离开，移除语音会话", playerId);
        }
        authenticator.revoke(playerId);
    }

    /** 取会话，测试与调试用。 */
    ServerSession session(UUID playerId) {
        return sessions.get(playerId);
    }
}
