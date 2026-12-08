package com.xiaozhi.voice.client;

import com.xiaozhi.voice.audio.api.OpusDecoder;
import com.xiaozhi.voice.audio.mic.MicRecorder;
import com.xiaozhi.voice.audio.mic.Microphone;
import com.xiaozhi.voice.audio.opus.LwjglOpusDecoder;
import com.xiaozhi.voice.audio.spatial.Attenuation;
import com.xiaozhi.voice.audio.spatial.SpatialAudioEngine;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.data.PlayerVoiceState;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.PlayerStatePacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpSoundPacket;
import com.xiaozhi.voice.server.PlayerView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 客户端语音管理器。
 *
 * <p>状态机：
 * <pre>
 *   DISCONNECTED ──收到 Welcome+Secret──▶ CONNECTING ──认证成功──▶ CONNECTED
 *        ▲                                     │                      │
 *        │                                     ▼                      │
 *        └───────── 重连/退服 ──────── FAILED ◀──认证失败──────────────┘
 * </pre>
 *
 * <p>线程模型：{@link #tick()} 必须在客户端主线程调用（OpenAL 约束），
 * 内部负责：收包播放、位置同步、保活、按键状态检测、重连退避。
 */
public class ClientManager {

    private static final Logger LOG = LoggerFactory.getLogger(ClientManager.class);

    /** 重连退避：起始 1 秒，每次翻倍，上限 30 秒。 */
    private static final long RECONNECT_BASE_MS = 1_000L;
    private static final long RECONNECT_MAX_MS = 30_000L;
    /** 超过该时间未收到服务端任何包，判定连接失效。 */
    private static final long CONNECTION_TIMEOUT_MS = 10_000L;
    /** 音频包与语音状态上报的节流（毫秒）。 */
    private static final long STATE_REPORT_INTERVAL_MS = 500L;

    public enum State {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        FAILED
    }

    private final ClientEnvironment env;
    private final UUID playerId;

    private volatile State state = State.DISCONNECTED;
    private VoiceClient voiceClient;

    // 服务端下发的配置
    private volatile ConfigSnapshot config;

    /** 当前所在语音群组，不在群组时为 null。 */
    private volatile com.xiaozhi.voice.protocol.data.VoiceGroup currentGroup;

    /**
     * 最近一次听到某玩家说话的时间戳。
     *
     * <p>HUD 用它显示"谁在说话"。用时间戳而非布尔标志：
     * 音频包是离散到达的，只看最后一包判断不出"已经停了"。
     */
    private final Map<UUID, Long> lastHeard = new java.util.concurrent.ConcurrentHashMap<>();

    /** 超过这么久没收到音频，就算他不在说话了。 */
    private static final long SPEAKING_TIMEOUT_MS = 500L;

    /** HUD 位置与拖拽状态（仅客户端本地）。 */
    private final HudPosition hudPosition = new HudPosition();
    private volatile byte[] secret;
    private volatile InetSocketAddress voiceAddress;

    // 音频资源
    private SpatialAudioEngine audioEngine;
    private OpusDecoder decoder;
    private Microphone microphone;
    private MicRecorder recorder;

    // 说话状态
    private volatile boolean talking;
    private volatile boolean whispering;
    /** 自己对别人的静音列表（本地静音，服务端不知道）。 */
    private final Map<UUID, Boolean> localMuted = new ConcurrentHashMap<>();

    // 定时
    private long lastKeepAlive;
    private long lastStateReport;
    private long nextReconnectAt;
    private long reconnectDelay = RECONNECT_BASE_MS;

    public ClientManager(ClientEnvironment env, UUID playerId) {
        this.env = env;
        this.playerId = playerId;
    }

    // ── 生命周期 ────────────────────────────────────────────

    /**
     * 玩家进服时调用（收到 Welcome 包之前）。
     *
     * <p>初始化音频资源。若音频设备不可用，语音功能自动禁用但不影响游戏。
     */
    public void initialize() {
        // HUD 位置是本地偏好，进服务器时读一次
        hudPosition.load(env.configDir());
        try {
            // 配置可能还没下发，先用线性；onConfig 到了再换成服务端指定的模型
            audioEngine = SpatialAudioEngine.create(Attenuation.LINEAR);
            decoder = new LwjglOpusDecoder();
            microphone = new Microphone(null);  // null = 默认设备
            recorder = new MicRecorder(microphone, this::onMicPacket);
            LOG.info("客户端音频资源已初始化");
        } catch (Throwable t) {
            LOG.error("音频初始化失败，语音功能将不可用", t);
            env.notifyError("语音功能初始化失败：" + t.getMessage());
            shutdownAudio();
        }
    }

    /** 玩家退服时调用。 */
    public void shutdown() {
        disconnectVoice();
        shutdownAudio();
        state = State.DISCONNECTED;
    }

    private void shutdownAudio() {
        if (recorder != null) {
            recorder.close();
            recorder = null;
        }
        if (microphone != null) {
            microphone.close();
            microphone = null;
        }
        if (decoder != null) {
            decoder.close();
            decoder = null;
        }
        if (audioEngine != null) {
            audioEngine.close();
            audioEngine = null;
        }
    }

    // ── MC 通道包处理 ───────────────────────────────────────

    /**
     * 分发来自服务端的包。
     *
     * <p>各平台收到载荷后统一调这里，避免每个平台都写一遍 switch。
     *
     * @return 是否识别并处理了该包
     */
    public boolean accept(com.xiaozhi.voice.protocol.McPacket packet) {
        if (packet instanceof WelcomePacket welcome) {
            onWelcome(welcome);
        } else if (packet instanceof SecretPacket secret) {
            onSecret(secret);
        } else if (packet instanceof ConfigPacket config) {
            onConfig(config);
        } else if (packet instanceof ErrorPacket error) {
            onError(error);
        } else if (packet instanceof PlayerStatePacket state) {
            onPlayerState(state);
        } else if (packet instanceof com.xiaozhi.voice.protocol.packet.GroupPacket group) {
            onGroup(group);
        } else {
            return false;
        }
        return true;
    }

    /** 向服务端发起语音握手。 */
    public void sendHello() {
        env.sendToServer(com.xiaozhi.voice.protocol.packet.HelloPacket.create("0.1.0"));
    }

    /** 收到服务端握手回应。 */
    public void onWelcome(WelcomePacket welcome) {
        if (welcome.protocolVersion() != com.xiaozhi.voice.protocol.Protocol.VERSION) {
            env.notifyError("语音协议版本不兼容（服务端 " + welcome.protocolVersion()
                    + "，客户端 " + com.xiaozhi.voice.protocol.Protocol.VERSION + "）");
            state = State.FAILED;
            return;
        }

        // 决定语音服务器地址
        PlayerView local = env.localPlayer();
        if (local == null) {
            return;
        }
        String host = welcome.voiceHost();
        if (host.isEmpty()) {
            // 未指定则用 MC 连接的主机
            InetSocketAddress mcAddr = env.mcServerAddress();
            if (mcAddr == null) {
                env.notifyError("无法确定语音服务器地址");
                return;
            }
            host = mcAddr.getHostString();
        }
        voiceAddress = new InetSocketAddress(host, welcome.voicePort());
        LOG.info("语音服务器地址: {}", voiceAddress);

        // 密钥通常紧跟其后到达，若已到达则直接连
        tryConnect();
    }

    /** 收到 UDP 认证密钥。 */
    public void onSecret(SecretPacket packet) {
        this.secret = packet.secret();
        tryConnect();
    }

    /** 收到配置快照或配置更新。 */
    public void onConfig(ConfigPacket packet) {
        ConfigSnapshot newConfig = packet.snapshot();
        ConfigSnapshot old = this.config;
        this.config = newConfig;

        // 衰减模型变了要立刻生效（不重连、不重启）
        Attenuation model = Attenuation.byName(newConfig.attenuationModel());
        if (audioEngine != null && audioEngine.attenuation() != model) {
            audioEngine.setAttenuation(model);
            env.notifyPlayer("衰减模型切换为 " + newConfig.attenuationModel());
        }

        if (old == null) {
            LOG.info("已接收服务端配置");
            return;
        }

        // 端口或地址变了 → 需要重连
        boolean endpointChanged = newConfig.voicePort() != old.voicePort()
                || !newConfig.voiceHost().equals(old.voiceHost());
        if (endpointChanged) {
            env.notifyPlayer("语音服务器地址已变更，正在重连...");
            updateEndpoints(newConfig);
            disconnectVoice();
            scheduleReconnect(0);
            return;
        }

        // 编解码参数变了 → 重建解码器
        if (!newConfig.codec().equals(old.codec())) {
            LOG.info("编码模式变更: {} → {}", old.codec(), newConfig.codec());
            rebuildDecoder();
        }

    }

    /** 收到服务端错误。 */
    public void onError(ErrorPacket packet) {
        env.notifyError("语音服务错误：" + packet.message());
        if (packet.code() == ErrorPacket.ErrorCode.VERSION_MISMATCH
                || packet.code() == ErrorPacket.ErrorCode.AUTH_FAILED) {
            state = State.FAILED;
            disconnectVoice();
        }
    }

    /** 收到其他玩家的语音状态。 */
    public void onPlayerState(PlayerStatePacket packet) {
        // 目前只用于 UI 显示（谁在说话/静音），不参与音频决策
        // 服务端已经在转发时按状态过滤了
    }

    private void updateEndpoints(ConfigSnapshot cfg) {
        String host = cfg.voiceHost();
        if (host.isEmpty()) {
            InetSocketAddress mc = env.mcServerAddress();
            if (mc != null) {
                host = mc.getHostString();
            }
        }
        voiceAddress = new InetSocketAddress(host, cfg.voicePort());
    }

    private void rebuildDecoder() {
        if (decoder != null) {
            decoder.close();
        }
        try {
            decoder = new LwjglOpusDecoder();
        } catch (Throwable t) {
            LOG.error("重建解码器失败", t);
            decoder = null;
        }
    }

    // ── 连接管理 ────────────────────────────────────────────

    private void tryConnect() {
        if (voiceAddress == null || secret == null) {
            return;  // 还缺信息，等另一半到齐
        }
        if (state == State.CONNECTED || state == State.CONNECTING) {
            return;
        }

        state = State.CONNECTING;
        voiceClient = new VoiceClient(playerId);
        try {
            voiceClient.connect(voiceAddress, secret);
            // 密钥一次性，用掉就清空，重连要重新申请
            secret = null;
        } catch (IOException e) {
            LOG.error("连接语音服务失败", e);
            state = State.FAILED;
            scheduleReconnect(RECONNECT_BASE_MS);
        }
    }

    private void disconnectVoice() {
        if (recorder != null && recorder.isRecording()) {
            recorder.stop();
            talking = false;
        }
        if (voiceClient != null) {
            voiceClient.disconnect();
            voiceClient = null;
        }
        if (state == State.CONNECTED || state == State.CONNECTING) {
            state = State.DISCONNECTED;
        }
    }

    private void scheduleReconnect(long delay) {
        reconnectDelay = Math.max(RECONNECT_BASE_MS, Math.min(reconnectDelay, RECONNECT_MAX_MS));
        nextReconnectAt = System.currentTimeMillis() + delay;
    }

    // ── 主线程 tick ─────────────────────────────────────────

    /**
     * 每 tick 调用（建议 20 TPS，即每 50ms）。
     *
     * <p>这个方法是客户端语音的驱动核心：播放音频、同步位置、检测按键、
     * 发送保活、处理重连。
     */
    public void tick() {
        if (env.localPlayer() == null) {
            // 不在世界里，停止一切
            if (state != State.DISCONNECTED) {
                disconnectVoice();
            }
            return;
        }

        long now = System.currentTimeMillis();

        // 状态推进
        syncState(now);

        if (state != State.CONNECTED) {
            maybeReconnect(now);
            return;
        }

        // 播放音频（必须在主线程）
        playIncoming();

        // 更新监听者位置
        updateListener();

        // 清理空闲声源
        if (audioEngine != null) {
            audioEngine.tick();
        }

        // 发送保活
        if (now - lastKeepAlive >= keepAliveInterval()) {
            lastKeepAlive = now;
            voiceClient.sendKeepAlive();
        }

        // 处理按键说话
        updateTalking();

        // 同步音频源位置
        syncSourcePositions();
    }

    private void syncState(long now) {
        if (voiceClient == null) {
            return;
        }
        VoiceClient.State vs = voiceClient.state();
        if (vs == VoiceClient.State.CONNECTED) {
            if (state != State.CONNECTED) {
                state = State.CONNECTED;
                env.notifyPlayer("语音已连接");
            }
        } else if (vs == VoiceClient.State.FAILED) {
            state = State.FAILED;
            String reason = voiceClient.failureReason();
            env.notifyError("语音连接失败：" + reason);
            disconnectVoice();
            scheduleReconnect(reconnectDelay);
            reconnectDelay = Math.min(reconnectDelay * 2, RECONNECT_MAX_MS);
        } else if (vs == VoiceClient.State.DISCONNECTED && state == State.CONNECTED) {
            state = State.DISCONNECTED;
            env.notifyPlayer("语音连接已断开");
            scheduleReconnect(RECONNECT_BASE_MS);
        }

        // 超时检测
        if (state == State.CONNECTED
                && voiceClient.millisSinceLastReceive() > CONNECTION_TIMEOUT_MS) {
            env.notifyError("语音连接超时");
            disconnectVoice();
            state = State.FAILED;
            scheduleReconnect(reconnectDelay);
        }
    }

    private void maybeReconnect(long now) {
        if (state == State.CONNECTED || now < nextReconnectAt) {
            return;
        }
        // 需要重新申请密钥：清空 secret，让平台层重新走 MC 通道申请
        secret = null;
        state = State.DISCONNECTED;
        env.sendToServer(com.xiaozhi.voice.protocol.packet.HelloPacket.create(clientVersion()));
    }

    private void playIncoming() {
        if (voiceClient == null || decoder == null || audioEngine == null) {
            return;
        }
        voiceClient.drainIncoming(this::playSound);
    }

    private void playSound(UdpSoundPacket sound) {
        if (audioEngine == null || decoder == null) {
            return;
        }
        // 本地静音
        if (Boolean.TRUE.equals(localMuted.get(sound.speakerId()))) {
            return;
        }
        PlayerView speaker = env.playerById(sound.speakerId());
        if (speaker == null || speaker.position() == null) {
            return;  // 说话者不在视野内
        }
        byte[] pcm = decoder.decode(sound.opusData());
        lastHeard.put(sound.speakerId(), System.currentTimeMillis());
        audioEngine.play(sound.speakerId(), speaker.position(), pcm, sound.maxDistance());
    }

    private void updateListener() {
        if (audioEngine == null) {
            return;
        }
        audioEngine.updateListener(
                env.cameraPosition(), env.cameraForward(), env.cameraUp());
    }

    /**
     * 清理已离开玩家的声源。
     *
     * <p>声源位置在每次收音频包时更新，玩家的移动由后续包刷新。
     * 玩家离开视野后的清理依赖 {@link SpatialAudioEngine} 内部的空闲超时机制。
     */
    private void syncSourcePositions() {
        // 当前不需要额外动作：playSound 时已更新位置，
        // 空闲声源由 audioEngine.tick() 回收。
    }

    /**
     * 根据触发方式决定录音的启停。
     *
     * <p>两种模式：
     * <ul>
     *   <li><b>PUSH_TO_TALK</b>：按住键才录音，松开就停（默认）</li>
     *   <li><b>VOICE_ACTIVITY</b>：录音常开，由 VAD 判断是否有人声，
     *       没人声的帧在 {@link MicRecorder} 里直接丢弃不发包。
     *       免按键，但会一直占用麦克风</li>
     * </ul>
     *
     * <p>两种模式下耳语都是独立键位，随时可切。
     */
    private void updateTalking() {
        if (recorder == null || voiceClient == null) {
            return;
        }

        // 耳语键在两种模式下都生效
        boolean newWhisper = env.isWhisperDown();
        if (newWhisper != whispering) {
            whispering = newWhisper;
            reportState();
        }

        ConfigSnapshot cfg = config;
        boolean voiceActivated = cfg != null
                && "VOICE_ACTIVITY".equalsIgnoreCase(cfg.activationMode());

        if (voiceActivated) {
            // 录音常开，是否"在说话"完全由 VAD 决定
            if (!recorder.isRecording()) {
                recorder.start();
            }
            boolean speaking = recorder.isSpeechDetected();
            if (speaking != talking) {
                talking = speaking;
                reportState();
            }
        } else {
            boolean shouldTalk = env.isPushToTalkDown();
            if (shouldTalk && !talking) {
                talking = true;
                recorder.start();
                reportState();
            } else if (!shouldTalk && talking) {
                talking = false;
                recorder.stop();
                reportState();
            }
        }
    }

    /** 麦克风编码完成后发送。 */
    private void onMicPacket(byte[] opus) {
        if (voiceClient == null || !voiceClient.isConnected()) {
            return;
        }
        voiceClient.sendMic(opus, whispering, false);
    }

    private long keepAliveInterval() {
        ConfigSnapshot cfg = config;
        return cfg == null ? 1000L : Math.max(200L, cfg.keepAlive());
    }

    // ── 对外操作 ────────────────────────────────────────────

    /** 手动切换自己的静音（本地表现，仍会发送音频）。 */
    public void setLocalMuted(UUID speakerId, boolean muted) {
        if (muted) {
            localMuted.put(speakerId, true);
            if (audioEngine != null) {
                audioEngine.remove(speakerId);
            }
        } else {
            localMuted.remove(speakerId);
        }
    }

    public boolean isLocalMuted(UUID speakerId) {
        return Boolean.TRUE.equals(localMuted.get(speakerId));
    }

    /** 上报自身语音状态到服务端。 */
    private void reportState() {
        long now = System.currentTimeMillis();
        if (now - lastStateReport < STATE_REPORT_INTERVAL_MS) {
            return;
        }
        lastStateReport = now;
        env.sendToServer(new PlayerStatePacket(playerId,
                new PlayerVoiceState(false, false, whispering, null)));
    }

    /** 处理群组状态更新。 */
    private void onGroup(com.xiaozhi.voice.protocol.packet.GroupPacket packet) {
        var GROUP = com.xiaozhi.voice.protocol.packet.GroupAction.UPDATE;
        if (packet.action() != GROUP) {
            return;
        }
        var previous = this.currentGroup;
        this.currentGroup = packet.group();

        // 退出或更换群组时，把旧群组的成员提示清掉
        if (packet.group() == null && previous != null) {
            env.notifyPlayer("已离开群组 " + previous.name());
        }
    }

    /** 当前群组，不在群组返回 null。HUD 用。 */
    public com.xiaozhi.voice.protocol.data.VoiceGroup currentGroup() {
        return currentGroup;
    }

    /**
     * 当前正在说话的玩家（含自己）。
     *
     * @param limit 最多返回几个
     */
    public List<UUID> activeSpeakers(int limit) {
        long now = System.currentTimeMillis();
        List<UUID> out = new java.util.ArrayList<>(limit);
        lastHeard.forEach((id, ts) -> {
            if (now - ts <= SPEAKING_TIMEOUT_MS && out.size() < limit) {
                out.add(id);
            }
        });
        return out;
    }

    /**
     * HUD 要显示的信息。
     *
     * <p>只给结构化数据，不拼字符串——拼接和渲染交给各平台，
     * 这样每处都能按自己的字体/语言习惯来。
     *
     * @param talking         自己是否在说话
     * @param whispering      是否耳语模式
     * @param groupName       群组名，不在群组为 null
     * @param groupSize       群组人数
     * @param nearbySpeakers  附近正在说话的人数（不含自己）
     * @param activationMode  PUSH_TO_TALK / VOICE_ACTIVITY
     */
    public record HudInfo(boolean talking, boolean whispering, String groupName,
                          int groupSize, int nearbySpeakers, String activationMode) {
    }

    /** 生成 HUD 数据。未连接时返回 null（不显示）。 */
    public HudInfo hudInfo() {
        if (config == null || voiceClient == null || !voiceClient.isConnected()) {
            return null;
        }
        int speakers = 0;
        for (UUID id : activeSpeakers(64)) {
            if (!id.equals(playerId)) {
                speakers++;
            }
        }
        var group = currentGroup;
        return new HudInfo(
                talking,
                whispering,
                group == null ? null : group.name(),
                group == null ? 0 : group.members().size(),
                speakers,
                config.activationMode());
    }

    /**
     * HUD 要显示的说话者。
     *
     * <p>为什么要"自己的头像常驻"：不然你不说话时整个 HUD 消失，
     * 想拖都找不到把手。
     *
     * <p>只列最近说过话的人 —— 客户端只知道谁发过音频包，
     * 不知道"附近有谁但没说话"。要显示那些得让服务端下发玩家列表，
     * 那是另一个量级的改动。
     */
    public record SpeakerEntry(UUID uuid, String name, boolean speaking, boolean isSelf) {
    }

    /** 说话者列表，自己永远排第一。 */
    public List<SpeakerEntry> speakers() {
        List<SpeakerEntry> out = new java.util.ArrayList<>();

        // 自己常驻
        PlayerView self = env.localPlayer();
        String selfName = self != null ? self.name() : shortId(playerId);
        out.add(new SpeakerEntry(playerId, selfName, talking, true));

        // 最近说过话的其他人
        for (UUID id : activeSpeakers(16)) {
            if (id.equals(playerId)) {
                continue;
            }
            PlayerView view = env.playerById(id);
            out.add(new SpeakerEntry(id,
                    view != null ? view.name() : shortId(id), true, false));
        }
        return out;
    }

    private static String shortId(UUID id) {
        return id.toString().substring(0, 8);
    }

    /** HUD 位置（含拖拽状态）。 */
    public HudPosition hudPosition() {
        return hudPosition;
    }

    /** 保存 HUD 位置（拖拽结束或退出时调用）。 */
    public void saveHudPosition() {
        hudPosition.saveIfDirty(env.configDir());
    }

    public State state() {
        return state;
    }

    public boolean isTalking() {
        return talking;
    }

    public boolean isWhispering() {
        return whispering;
    }

    public ConfigSnapshot config() {
        return config;
    }

    private static String clientVersion() {
        return "0.1.0";
    }
}
