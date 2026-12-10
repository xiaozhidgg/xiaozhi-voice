package com.xiaozhi.voice.client;

import com.xiaozhi.voice.audio.api.OpusDecoder;
import com.xiaozhi.voice.audio.mic.MicRecorder;
import com.xiaozhi.voice.audio.mic.Microphone;
import com.xiaozhi.voice.audio.opus.LwjglOpusDecoder;
import com.xiaozhi.voice.audio.spatial.Attenuation;
import com.xiaozhi.voice.audio.spatial.SpatialAudioEngine;
import com.xiaozhi.voice.audio.util.AudioUtil;
import com.xiaozhi.voice.client.caption.CaptionSettings;
import com.xiaozhi.voice.client.caption.LiveCaptions;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.data.PlayerVoiceState;
import com.xiaozhi.voice.protocol.data.VoiceGroup;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.GroupAction;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import com.xiaozhi.voice.protocol.packet.GroupRangePacket;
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
import java.util.function.LongSupplier;
import java.util.concurrent.atomic.AtomicLong;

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
    /** 为 MC 握手响应及 UDP 认证分别保留一段等待时间。 */
    private static final long HANDSHAKE_TIMEOUT_MS = 5_000L;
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
    private final LongSupplier clock;

    private volatile State state = State.DISCONNECTED;
    private volatile VoiceClient voiceClient;
    private final ClientVoiceSettings localSettings = new ClientVoiceSettings();
    private volatile boolean microphoneTest, microphoneMuted, hearingDisabled;
    private volatile Monitor monitor = Monitor.NONE;
    private volatile long monitorToken;
    private volatile boolean loopbackSupported;
    private volatile MicrophoneCalibration calibration;
    private final java.util.concurrent.ArrayBlockingQueue<byte[]> localMonitor = new java.util.concurrent.ArrayBlockingQueue<>(16);
    private OpusDecoder monitorDecoder;
    private long monitorDeadline, echoRttMs = -1;
    private String diagnosticReason = "waiting";
    public enum Monitor { NONE, LOCAL, SERVER }
    private volatile AudioUtil.PcmLevel micLevel = AudioUtil.PcmLevel.SILENT;
    private AudioUtil.PcmLevel outputLevel = AudioUtil.PcmLevel.SILENT;
    private volatile long micLevelAt;
    private long outputLevelAt, lastDiagnosticsLog, audioRejected, sourcesMissing;
    private final AtomicLong audioSent = new AtomicLong();

    // 服务端下发的配置
    private volatile ConfigSnapshot config;
    private volatile boolean adminConfigSupported;
    private volatile boolean groupInvitesSupported;
    private volatile boolean groupRangeSupported;
    private volatile GroupRangePacket latestGroupRange;
    private GroupPacket incomingInvite;
    private volatile AdminConfigPacket.Response latestAdminConfig;
    private int adminRequestId;

    /** 当前所在语音群组，不在群组时为 null。 */
    private volatile VoiceGroup currentGroup;
    private volatile GroupPacket latestGroupList;
    private volatile GroupPacket latestGroupUpdate;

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
    private InetSocketAddress voiceFallback;
    private int advertisedVoicePort;
    private boolean fallbackAttempted;

    // 音频资源
    private SpatialAudioEngine audioEngine;
    private LiveCaptions captions;
    private volatile LiveCaptions captionMicTest;
    private volatile boolean captionMicActive;
    private long captionMicDeadline;
    private String liveOutputDevice = "";
    private OpusDecoder decoder;
    private Microphone microphone;
    private MicRecorder recorder;

    // 说话状态
    private volatile boolean talking;
    private volatile boolean whispering;


    // 定时
    private long lastKeepAlive;
    private long lastStateReport;
    private long nextReconnectAt;
    private long authDeadline;
    private long reconnectDelay = RECONNECT_BASE_MS;

    public ClientManager(ClientEnvironment env, UUID playerId) {
        this(env, playerId, System::currentTimeMillis);
    }

    ClientManager(ClientEnvironment env, UUID playerId, LongSupplier clock) {
        this.env = env;
        this.playerId = playerId;
        this.clock = clock;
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
        try { localSettings.load(env.configDir()); }
        catch (IOException e) { LOG.warn("读取客户端语音配置失败: {}", e.toString()); }
        refreshCaptions();
        try {
            // 配置可能还没下发，先用线性；onConfig 到了再换成服务端指定的模型
            try { audioEngine = SpatialAudioEngine.create(Attenuation.LINEAR, localSettings.outputDevice()); liveOutputDevice = localSettings.outputDevice(); }
            catch (RuntimeException invalidDevice) {
                if (localSettings.outputDevice().isEmpty()) throw invalidDevice;
                audioEngine = SpatialAudioEngine.create(Attenuation.LINEAR);
                env.notifyPlayer("语音输出设备不可用，已使用默认设备");
            }
            audioEngine.setPlayerGain(localSettings::playbackMultiplier);
            decoder = new LwjglOpusDecoder();
            microphone = new Microphone(localSettings.inputDevice().isEmpty() ? null : localSettings.inputDevice());
            recorder = new MicRecorder(microphone, this::onMicPacket);
            recorder.setInputVolume(localSettings.microphoneVolume());
            recorder.setNoiseStrength(localSettings.effectiveNoiseStrength());
            refreshMicMeter();
            LOG.info("客户端音频资源已初始化");
        } catch (Throwable t) {
            LOG.error("音频初始化失败，语音功能将不可用", t);
            env.notifyError("语音功能初始化失败：" + t.getMessage());
            shutdownAudio();
        }
    }

    /** 玩家退服时调用。 */
    public void shutdown() {
        closeCaptionMicTest();
        setMicrophoneTest(false);
        saveClientSettings();
        disconnectVoice();
        shutdownAudio();
        if (captions != null) { captions.close(); captions = null; }
        config = null;
        adminConfigSupported = false;
        groupInvitesSupported = false;
        groupRangeSupported = false;
        loopbackSupported = false;
        latestGroupRange = null;
        incomingInvite = null;
        latestAdminConfig = null;
        currentGroup = null;
        latestGroupList = null;
        latestGroupUpdate = null;
        voiceAddress = null;
        resetVoiceFallback();
        advertisedVoicePort = 0;
        secret = null;
        nextReconnectAt = 0;
        reconnectDelay = RECONNECT_BASE_MS;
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
        } else if (packet instanceof AdminConfigPacket.Response response) {
            latestAdminConfig = response;
        } else if (packet instanceof GroupRangePacket range) {
            if (range.action() == GroupRangePacket.Action.STATE) latestGroupRange = range;
        } else if (packet instanceof GroupPacket group) {
            onGroup(group);
        } else {
            return false;
        }
        return true;
    }

    /** 向服务端发起语音握手。 */
    public void sendHello() {
        scheduleReconnect(HANDSHAKE_TIMEOUT_MS);
        env.sendToServer(com.xiaozhi.voice.protocol.packet.HelloPacket.create(clientVersion()));
    }

    /** 收到服务端握手回应。 */
    public void onWelcome(WelcomePacket welcome) {
        if (welcome.protocolVersion() != com.xiaozhi.voice.protocol.Protocol.VERSION) {
            env.notifyError("语音协议版本不兼容（服务端 " + welcome.protocolVersion()
                    + "，客户端 " + com.xiaozhi.voice.protocol.Protocol.VERSION + "）");
            state = State.FAILED;
            return;
        }

        adminConfigSupported = welcome.adminConfigSupported();
        groupInvitesSupported = welcome.groupInvitesSupported();
        groupRangeSupported = welcome.groupRangeSupported();
        loopbackSupported = welcome.voiceLoopbackSupported();

        // 决定语音服务器地址
        PlayerView local = env.localPlayer();
        if (local == null) {
            return;
        }
        if (advertisedVoicePort!=welcome.voicePort()) resetVoiceFallback();
        advertisedVoicePort=welcome.voicePort();
        selectEndpoint(welcome.voiceHost(),advertisedVoicePort);
        if(voiceAddress==null){connectionFailed("无法解析语音主机：请填写域名或 IP");return;}
        LOG.info("语音服务器地址: {}", voiceAddress);

        // 密钥通常紧跟其后到达，若已到达则直接连
        tryConnect();
    }

    /** 收到 UDP 认证密钥。 */
    public void onSecret(SecretPacket packet) {
        if (state != State.CONNECTING && state != State.CONNECTED) {
            this.secret = packet.secret();
            tryConnect();
        }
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
            // Welcome may precede the first config push; retry an unresolved primary once policy arrives.
            if (newConfig.voiceAutoDetectOnFailure() && state == State.FAILED && "bad_address".equals(diagnosticReason))
                scheduleReconnect(0);
            return;
        }

        // 端口或地址变了 → 需要重连
        boolean fallbackPolicyChanged = newConfig.voiceAutoDetectOnFailure() != old.voiceAutoDetectOnFailure();
        boolean endpointChanged = newConfig.voicePort() != old.voicePort()
                || !newConfig.voiceHost().equals(old.voiceHost())
                || fallbackPolicyChanged && (voiceFallback!=null || state==State.FAILED);
        if (fallbackPolicyChanged && !endpointChanged) resetVoiceFallback();
        if (endpointChanged) {
            env.notifyPlayer("语音服务器地址已变更，正在重连...");
            resetVoiceFallback();
            advertisedVoicePort=newConfig.voicePort();
            selectEndpoint(newConfig.voiceHost(),advertisedVoicePort);
            secret=null;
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

    private void resetVoiceFallback() { voiceFallback=null;fallbackAttempted=false; }

    private void selectEndpoint(String advertised,int port) {
        if (voiceFallback!=null) { voiceAddress=voiceFallback;return; }
        try { voiceAddress=VoiceEndpoint.primary(advertised,env.mcServerAddress(),port); }
        catch(IllegalArgumentException invalid){voiceAddress=null;diagnosticReason="bad_address";}
    }

    public String detectedGameIp() { return VoiceEndpoint.numericIp(env.mcServerAddress()); }
    public String activeVoiceIp() { return VoiceEndpoint.numericIp(voiceAddress); }
    public int activeVoicePort() { return advertisedVoicePort; }
    public boolean usingVoiceFallback() { return voiceFallback!=null; }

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

        if (voiceAddress.isUnresolved()) {
            connectionFailed("无法解析语音主机：" + voiceAddress.getHostString());
            return;
        }
        state = State.CONNECTING;
        authDeadline = clock.getAsLong() + HANDSHAKE_TIMEOUT_MS;
        voiceClient = new VoiceClient(playerId);
        try {
            voiceClient.connect(voiceAddress, secret);
            // 密钥一次性，用掉就清空，重连要重新申请
            secret = null;
        } catch (IOException e) {
            LOG.error("连接语音服务失败", e);
            connectionFailed("无法连接语音服务");
        }
    }

    private void disconnectVoice() {
        if (captions != null) captions.reset();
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
        nextReconnectAt = clock.getAsLong() + delay;
    }

    private void connectionFailed(String message) {
        boolean eligible = message.contains("解析") || message.contains("超时") || message.equals("无法连接语音服务");
        var currentConfig=config;
        var candidate = eligible && currentConfig!=null && currentConfig.voiceAutoDetectOnFailure() && !fallbackAttempted
                ? VoiceEndpoint.fallback(env.mcServerAddress(),voiceAddress,advertisedVoicePort) : null;
        disconnectVoice();
        state = State.FAILED;
        secret = null;
        diagnosticReason = message.contains("解析") ? "bad_address" : message.contains("认证超时") ? "udp_timeout" : "link_failed";
        if(candidate!=null) {
            fallbackAttempted=true;
            voiceFallback=candidate;
            voiceAddress=candidate;
            env.notifyPlayer("语音连接失败，已检测并改用游戏 IP 重试："+VoiceEndpoint.numericIp(candidate));
            scheduleReconnect(0);
            return;
        }
        if(voiceFallback!=null)voiceFallback=null;
        env.notifyError(message);
        scheduleReconnect(reconnectDelay);
        reconnectDelay = Math.min(reconnectDelay * 2, RECONNECT_MAX_MS);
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

        long now = clock.getAsLong();

        // 状态推进
        syncState(now);
        serviceMicrophoneTools(now);
        if (localSettings.debug() && (lastDiagnosticsLog == 0 || now - lastDiagnosticsLog >= 5_000)) {
            lastDiagnosticsLog = now;
            LOG.info("[VoiceDebug] {}", diagnostics());
            if (captions != null) LOG.info("[CaptionDebug] {}", captionDiagnostics());
        }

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
                reconnectDelay = RECONNECT_BASE_MS;
                diagnosticReason = "connected";
                env.notifyPlayer("语音已连接");
            }
        } else if (vs == VoiceClient.State.FAILED) {
            connectionFailed("语音连接失败：" + voiceClient.failureReason());
        } else if (vs == VoiceClient.State.AUTHENTICATING && now >= authDeadline) {
            connectionFailed("语音认证超时");
        } else if (vs == VoiceClient.State.DISCONNECTED && state == State.CONNECTED) {
            state = State.DISCONNECTED;
            env.notifyPlayer("语音连接已断开");
            scheduleReconnect(RECONNECT_BASE_MS);
        }

        // 超时检测
        if (state == State.CONNECTED
                && voiceClient.millisSinceLastReceive() > Math.max(CONNECTION_TIMEOUT_MS, 3 * keepAliveInterval())) {
            connectionFailed("语音连接超时");
        }
    }

    private void maybeReconnect(long now) {
        if (state == State.CONNECTING || state == State.CONNECTED || now < nextReconnectAt) {
            return;
        }
        // 需要重新申请密钥：清空 secret，让平台层重新走 MC 通道申请
        secret = null;
        state = State.DISCONNECTED;
        sendHello();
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
        if (hearingDisabled || isLocalMuted(sound.speakerId())) {
            return;
        }
        PlayerView speaker = sound.fromGroup() ? null : env.playerById(sound.speakerId());
        var position = sound.fromGroup() ? env.cameraPosition() : speaker == null ? null : speaker.position();
        if (position == null) {
            if (localSettings.debug()) sourcesMissing++;
            return;
        }
        CaptionSettings.Channel channel = CaptionSettings.Channel.of(sound.fromGroup(), sound.whisper());
        if (captions != null && !microphoneTest && !playerId.equals(sound.speakerId()) &&
                (sound.fromGroup() ? audioEngine.groupGain(sound.speakerId()) : audioEngine.effectiveGain(sound.speakerId(),position,sound.maxDistance())) > 0) {
            captions.audio(sound.speakerId(),channel,sound.opusData());
        }
        byte[] pcm = decoder.decode(sound.opusData());
        lastHeard.put(sound.speakerId(), System.currentTimeMillis());
        boolean queued = sound.fromGroup() ? audioEngine.playGroup(sound.speakerId(), position, pcm)
                : audioEngine.play(sound.speakerId(), position, pcm, sound.maxDistance());
        if (localSettings.debug()) {
            if (!queued) audioRejected++;
            else {
                outputLevel = AudioUtil.measurePcm(pcm, sound.fromGroup() ? audioEngine.groupGain(sound.speakerId())
                        : audioEngine.effectiveGain(sound.speakerId(), position, sound.maxDistance()));
                outputLevelAt = System.currentTimeMillis();
            }
        }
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
        if (recorder == null || voiceClient == null || microphoneTest || microphoneMuted) return;

        // 耳语键在两种模式下都生效
        boolean newWhisper = env.isWhisperDown();
        if (newWhisper != whispering) {
            whispering = newWhisper;
            reportState();
        }

        boolean voiceActivated = "VOICE_ACTIVITY".equals(effectiveActivation());
        recorder.setVadThresholdDb(voiceActivated ? localSettings.activationThresholdDb() : 0);
        recorder.setPrerollEnabled(voiceActivated);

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
            if (shouldTalk && !recorder.isRecording()) recorder.start();
            if (!shouldTalk && recorder.isRecording()) recorder.stop();
            if (talking != shouldTalk) {
                talking = shouldTalk;
                reportState();
            }
        }
    }

    /** 麦克风编码完成后发送。 */
    private void onMicPacket(byte[] opus) {
        VoiceClient link = voiceClient;
        if (microphoneTest) {
            LiveCaptions trial = captionMicTest;
            if (captionMicActive && trial != null && !microphoneMuted) {
                trial.audio(playerId, CaptionSettings.Channel.NEARBY, opus);
                return;
            }
            Monitor active = monitor;
            if (active == Monitor.LOCAL) {
                if (!localMonitor.offer(opus)) { localMonitor.poll(); localMonitor.offer(opus); }
            } else if (active == Monitor.SERVER && !microphoneMuted && link != null && loopbackSupported) {
                link.sendLoopback(opus, monitorToken);
            }
            return;
        }
        if (microphoneMuted || link == null || !link.isConnected()) return;
        link.sendMic(opus, whispering, currentGroup != null);
        audioSent.incrementAndGet();
    }

    private long keepAliveInterval() {
        ConfigSnapshot cfg = config;
        return cfg == null ? 1000L : Math.max(200L, cfg.keepAlive());
    }

    public ClientVoiceSettings clientSettings() { return localSettings; }
    public List<LiveCaptions.Line> captionLines() { return captions == null ? List.of() : captions.lines(); }
    public List<LiveCaptions.Line> captionHistory() { return captions == null ? List.of() : captions.historyLines(); }
    public void configureCaptionHistory(CaptionSettings.History history) {
        localSettings.captions().setHistory(history);
        localSettings.markCaptionsDirty();
        if (captions != null) captions.configureHistory(history);
    }
    public void clearCaptionHistory() { if (captions != null) captions.clearHistory(); }
    public LiveCaptions.Status captionStatus() { return captions == null ? LiveCaptions.Status.OFF : captions.status(); }
    public LiveCaptions.Diagnostics captionDiagnostics() { return captions == null ? LiveCaptions.Diagnostics.OFF : captions.diagnostics(); }
    public boolean captionMicActive() { return captionMicActive; }
    public boolean hasCaptionMicTest() { return captionMicTest != null; }
    public List<LiveCaptions.Line> captionMicLines() {
        var trial=captionMicTest;
        return trial==null?List.of():trial.lines();
    }
    public LiveCaptions.Diagnostics captionMicDiagnostics() {
        var trial=captionMicTest;
        return trial==null?captionDiagnostics():trial.diagnostics();
    }
    public String captionTestName() {
        var self=env.localPlayer();
        return self==null?shortId(playerId):self.name();
    }
    public boolean startCaptionMicTest() {
        var config=localSettings.captions();
        if (!config.ready() || microphoneMuted || recorder==null || microphone==null
                || microphone.getMixerName()==null || localSettings.microphoneVolume()==0) return false;
        closeCaptionMicTest();
        setMicrophoneTest(false);
        try { captionMicTest=new LiveCaptions(config.appId(),config.apiKey()); }
        catch (RuntimeException | LinkageError failure) { return false; }
        calibration=null;
        captionMicActive=true;
        captionMicDeadline=clock.getAsLong()+20_000;
        // Same input level and VAD as normal speech, with pre-roll so the first word can be tested.
        recorder.setVadThresholdDb("VOICE_ACTIVITY".equals(effectiveActivation())?localSettings.activationThresholdDb():0);
        recorder.setPrerollEnabled(true);
        if (setMicrophoneTest(true)) return true;
        closeCaptionMicTest();
        return false;
    }
    public void stopCaptionMicCapture() {
        if (!captionMicActive) return;
        captionMicActive=false;
        if (captionMicTest != null) captionMicTest.finishInput();
        setMicrophoneTest(false);
    }
    public void closeCaptionMicTest() {
        stopCaptionMicCapture();
        var trial=captionMicTest;
        captionMicTest=null;
        if (trial!=null)trial.close();
    }
    public void refreshCaptions() {
        if (captions != null) { captions.close(); captions = null; }
        var settings=localSettings.captions();
        if (settings.enabled() && settings.ready()) {
            try {
                captions = new LiveCaptions(settings.appId(), settings.apiKey());
                captions.configureHistory(settings.history());
                captions.pause(hearingDisabled || localSettings.masterVolume() == 0);
            } catch (RuntimeException | LinkageError error) { env.notifyError("实时字幕初始化失败"); }
        }
    }
    public void setMasterVolume(int value) {
        localSettings.setMasterVolume(value);
        if (captions != null) captions.pause(hearingDisabled || localSettings.masterVolume() == 0);
    }
    public void setPlayerVolume(UUID id,int value) {
        localSettings.setPlayerVolume(id,value);
        if (captions != null) captions.mute(id,value == 0 || isLocalMuted(id));
    }

    public List<String> inputDevices() { return Microphone.listDevices().stream().distinct().toList(); }
    public List<String> outputDevices() {
        try { return com.xiaozhi.voice.audio.spatial.AlContext.outputDevices(); }
        catch (RuntimeException | LinkageError e) { LOG.debug("无法列出语音输出设备", e); return List.of(); }
    }
    public String activeOutputDevice() { return liveOutputDevice; }
    public String activeInputDevice() { return microphone == null ? null : microphone.getMixerName(); }
    public boolean selectInputDevice(String name) {
        if (!name.isEmpty() && !inputDevices().contains(name)) return false;
        Microphone next = new Microphone(name.isEmpty() ? null : name);
        if (!name.isEmpty() && !name.equals(next.getMixerName())) { next.close(); return false; }
        MicRecorder capture;
        try { capture = new MicRecorder(next, this::onMicPacket); }
        catch (RuntimeException | LinkageError e) { next.close(); return false; }
        setMicrophoneTest(false);
        if (recorder != null) recorder.close();
        if (microphone != null) microphone.close();
        microphone = next;
        recorder = capture;
        talking = false;
        capture.setInputVolume(localSettings.microphoneVolume());
        capture.setNoiseStrength(localSettings.effectiveNoiseStrength());
        refreshMicMeter();
        localSettings.setInputDevice(name);
        return true;
    }
    public boolean selectOutputDevice(String name) {
        if (!name.isEmpty() && !outputDevices().contains(name)) return false;
        SpatialAudioEngine next;
        try { next = SpatialAudioEngine.create(audioEngine == null ? Attenuation.LINEAR : audioEngine.attenuation(), name); }
        catch (RuntimeException | LinkageError e) { LOG.warn("切换语音输出失败", e); return false; }
        setMicrophoneTest(false);
        if (audioEngine != null) audioEngine.close();
        audioEngine = next;
        audioEngine.setPlayerGain(localSettings::playbackMultiplier);
        liveOutputDevice = name;
        localSettings.setOutputDevice(name);
        return true;
    }

    public void setNoiseSuppression(boolean enabled,int strength) {
        localSettings.setNoiseSuppression(enabled,strength);
        if (recorder!=null) recorder.setNoiseStrength(localSettings.effectiveNoiseStrength());
    }

    public void setMicrophoneVolume(int percent) {
        localSettings.setMicrophoneVolume(percent);
        if (recorder != null) recorder.setInputVolume(localSettings.microphoneVolume());
    }

    public boolean saveClientSettings() {
        try { localSettings.save(env.configDir()); return true; }
        catch (IOException e) { LOG.warn("保存客户端语音配置失败: {}", e.toString()); return false; }
    }

    public String effectiveActivation() {
        ConfigSnapshot snapshot = config;
        return localSettings.effectiveMode(snapshot == null ? null : snapshot.activationMode());
    }

    public void setDiagnosticsEnabled(boolean enabled) {
        if (!enabled) setMicrophoneTest(false);
        localSettings.setDebug(enabled);
        lastDiagnosticsLog = 0;
        refreshMicMeter();
        LOG.info("[VoiceDebug] {}", enabled ? "enabled (metrics only)" : "disabled");
    }

    private void refreshMicMeter() {
        MicRecorder capture = recorder;
        if (capture != null) capture.setInputMeter(localSettings.debug() || microphoneTest ? frame -> {
            micLevel = AudioUtil.measurePcm(frame, 1F);
            micLevelAt = System.currentTimeMillis();
            var measurement = calibration;
            if (measurement != null) measurement.record(capture.rawRmsDbfs());
        } : null);
    }

    public boolean isMicrophoneTesting() { return microphoneTest; }

    /** Diagnostic capture never sends PCM/Opus to other clients. */
    public boolean setMicrophoneTest(boolean enabled) {
        if (enabled == microphoneTest) return enabled;
        if (enabled && recorder == null) return false;
        if (enabled) {
            microphoneTest = true;
            recorder.discardPreroll();
            refreshMicMeter();
            if (talking) { talking = false; reportState(); }
            recorder.start();
        } else {
            // Other microphone tools or a disconnect can stop the test as well.
            if (captionMicActive) {
                captionMicActive=false;
                if(captionMicTest!=null)captionMicTest.finishInput();
            }
            monitor = Monitor.NONE;
            monitorToken = 0;
            if (recorder != null) recorder.stop();
            microphoneTest = false;
            localMonitor.clear();
            if (monitorDecoder != null) { monitorDecoder.close(); monitorDecoder = null; }
            if (audioEngine != null) audioEngine.remove(playerId);
            var measurement = calibration;
            if (measurement != null) measurement.fail();
            refreshMicMeter();
            micLevelAt = 0;
        }
        return microphoneTest;
    }

    public Monitor monitor() { return monitor; }
    public long echoRttMs() { return echoRttMs; }
    public boolean canUseServerMonitor() {
        return loopbackSupported && !microphoneMuted && voiceClient != null && voiceClient.isConnected();
    }
    public boolean startMonitor(Monitor mode) {
        setMicrophoneTest(false);
        calibration = null;
        if (mode == Monitor.NONE || recorder == null || audioEngine == null || (mode == Monitor.SERVER && !canUseServerMonitor())) return false;
        monitorDecoder = new LwjglOpusDecoder();
        monitor = mode;
        monitorToken = System.nanoTime();
        echoRttMs = -1;
        monitorDeadline = clock.getAsLong() + 20_000;
        recorder.setPrerollEnabled(true);
        return setMicrophoneTest(true);
    }
    public boolean startCalibration() {
        setMicrophoneTest(false);
        if (recorder == null) return false;
        calibration = new MicrophoneCalibration();
        monitorDeadline = clock.getAsLong() + 12_000;
        return setMicrophoneTest(true);
    }
    public String calibrationStage() { return calibration == null ? "IDLE" : calibration.stage().name(); }
    public int calibrationSuggestion() { return calibration == null ? 0 : calibration.suggestion(); }
    public String diagnosticReason() {
        if (voiceClient != null && voiceClient.isConnected()) return audioRejected > 0 ? "playback_drops" : "connected";
        return diagnosticReason;
    }
    public String detectedVoiceHost() {
        var link = voiceClient;
        var current = link != null && link.isConnected() ? link.serverAddress() : env.mcServerAddress();
        return VoiceEndpoint.numericIp(current);
    }
    public int detectedVoicePort() {
        var link = voiceClient;
        var current = link != null && link.isConnected() ? link.serverAddress() : null;
        return current == null ? 0 : current.getPort();
    }
    public boolean isMicrophoneMuted() { return microphoneMuted; }
    public boolean isHearingDisabled() { return hearingDisabled; }
    public void toggleMicrophoneMuted() {
        microphoneMuted = !microphoneMuted;
        if (recorder != null) recorder.discardPreroll();
        if (microphoneMuted) {
            stopCaptionMicCapture();
            if (monitor == Monitor.SERVER) setMicrophoneTest(false);
            if (!microphoneTest && recorder != null) recorder.stop();
            talking = false;
        }
    }
    public void toggleHearingDisabled() {
        hearingDisabled = !hearingDisabled;
        if (captions != null) captions.pause(hearingDisabled || localSettings.masterVolume() == 0);
        if (hearingDisabled && audioEngine != null) audioEngine.clearSources();
    }

    private void serviceMicrophoneTools(long now) {
        if (captionMicActive && now>=captionMicDeadline) stopCaptionMicCapture();
        var link = voiceClient;
        if (link != null) link.drainLoopback(frame -> {
            var packet = frame.packet();
            long elapsed = frame.receivedNanos() - packet.sentNanos();
            if (monitor == Monitor.SERVER && packet.token() == monitorToken && elapsed >= 0 && elapsed <= 2_000_000_000L) {
                echoRttMs = elapsed / 1_000_000L;
                playMonitor(packet.opus());
            }
        });
        if (!microphoneTest) return;
        var measurement = calibration;
        if (((monitor != Monitor.NONE || measurement != null) && now >= monitorDeadline)
                || monitor == Monitor.SERVER && !canUseServerMonitor()
                || measurement != null && (measurement.stage() == MicrophoneCalibration.Stage.READY || measurement.stage() == MicrophoneCalibration.Stage.FAILED)) {
            setMicrophoneTest(false);
            return;
        }
        if (recorder != null && !recorder.isRecording()) recorder.start();
        if (monitor == Monitor.LOCAL) {
            byte[] opus;
            while ((opus = localMonitor.poll()) != null) playMonitor(opus);
        }
        if (monitor != Monitor.NONE && state != State.CONNECTED && audioEngine != null) audioEngine.tick();
    }

    private void playMonitor(byte[] opus) {
        if (monitorDecoder == null || audioEngine == null) return;
        var position = env.cameraPosition();
        if (position != null) audioEngine.playGroup(playerId, position, monitorDecoder.decode(opus));
    }

    public record Diagnostics(State state, String activation, boolean microphoneTest, int masterVolume, int microphoneVolume,
                              int activationThresholdDb, int rawMicrophoneDbfs,
                              AudioUtil.PcmLevel mic, AudioUtil.PcmLevel output,
                              long txAttempts, VoiceClient.AudioStats udp, long playbackDrops,
                              long unknownSpeakerFrames, long lastUdpReceiveMs) { }

    public Diagnostics diagnostics() {
        VoiceClient link = voiceClient;
        long now = System.currentTimeMillis();
        return new Diagnostics(state, effectiveActivation(), microphoneTest, localSettings.masterVolume(), localSettings.microphoneVolume(),
                localSettings.activationThresholdDb(), now - micLevelAt < 400 && recorder != null ? recorder.rawRmsDbfs() : -96,
                now - micLevelAt < 400 ? micLevel : AudioUtil.PcmLevel.SILENT,
                now - outputLevelAt < 400 ? outputLevel : AudioUtil.PcmLevel.SILENT,
                audioSent.get(), link == null ? VoiceClient.AudioStats.EMPTY : link.audioStats(),
                audioRejected, sourcesMissing, link == null ? -1 : link.millisSinceLastReceive());
    }

    // ── 对外操作 ────────────────────────────────────────────

    /** 手动切换自己的静音（本地表现，仍会发送音频）。 */
    public void setLocalMuted(UUID speakerId, boolean muted) {
        localSettings.setMuted(speakerId, muted);
        if (captions != null) captions.mute(speakerId,muted || localSettings.playerVolume(speakerId) == 0);
        if (muted) {
            lastHeard.remove(speakerId);
            if (audioEngine != null) audioEngine.remove(speakerId);
        }
        saveClientSettings();
    }

    public boolean isLocalMuted(UUID speakerId) {
        return localSettings.isMuted(speakerId);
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

    public boolean supportsAdminConfig() {
        return adminConfigSupported && config != null;
    }

    /** 客户端主线程调用；返回 0 表示对端不支持，其他值用于匹配应答。 */
    public int requestAdminConfig(AdminConfigPacket.Action action, String key, String value) {
        if (!supportsAdminConfig()) return 0;
        if (adminRequestId == Integer.MAX_VALUE) adminRequestId = 0;
        int id = ++adminRequestId;
        env.sendToServer(new AdminConfigPacket.Request(id, action, key, value));
        return id;
    }

    public AdminConfigPacket.Response latestAdminConfig() {
        return latestAdminConfig;
    }

    /** 收到配置表明 Minecraft 语音通道已握手；群组操作不依赖 UDP 已连通。 */
    public boolean groupMenuReady() {
        return config != null;
    }

    public boolean sendGroupRequest(GroupPacket request) {
        if (!groupMenuReady()) return false;
        env.sendToServer(request);
        return true;
    }

    public boolean supportsGroupInvites() { return groupInvitesSupported && groupMenuReady(); }
    public boolean supportsGroupRange() { return groupRangeSupported && groupMenuReady(); }
    public GroupRangePacket latestGroupRange() { return latestGroupRange; }
    public void requestGroupRange(String id, Integer newValue) {
        if (!supportsGroupRange()) return;
        env.sendToServer(new GroupRangePacket(newValue == null ? GroupRangePacket.Action.READ : GroupRangePacket.Action.SET,
                id, newValue == null ? 0 : newValue, ""));
    }

    public GroupPacket takeIncomingInvite() {
        GroupPacket invite = incomingInvite;
        incomingInvite = null;
        return invite;
    }

    private void onGroup(GroupPacket packet) {
        if (packet.action() == GroupAction.INVITE_OPEN && !packet.isError()) {
            incomingInvite = packet;
            return;
        }
        if (packet.action() == GroupAction.LIST) {
            latestGroupList = packet;
            return;
        }
        if (packet.action() == GroupAction.UPDATE && !packet.isError()) {
            // 兼容老服务端离组时回传剩余成员群组（不包含自己）。
            VoiceGroup group = packet.group();
            VoiceGroup next = group != null && group.members().contains(playerId) ? group : null;
            if (recorder != null && !java.util.Objects.equals(currentGroup == null ? null : currentGroup.id(), next == null ? null : next.id()))
                recorder.discardPreroll();
            currentGroup = next;
        }
        latestGroupUpdate = packet;
    }

    public GroupPacket latestGroupList() {
        return latestGroupList;
    }

    public GroupPacket latestGroupUpdate() {
        return latestGroupUpdate;
    }

    /** 当前群组，不在群组返回 null。 */
    public VoiceGroup currentGroup() {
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
                effectiveActivation());
    }

    /**
     * HUD 要显示的说话者。
     *
     * <p>为什么要"自己的头像常驻"：不然你不说话时整个 HUD 消失，
     * 想拖都找不到把手。
     *
     * <p>可选常驻当前群员；组外玩家仍仅在近期说话时出现。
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

        var ids = new java.util.LinkedHashSet<UUID>();
        var group = currentGroup;
        if (hudPosition.pinGroupMembers() && group != null) ids.addAll(group.members());
        var active = activeSpeakers(16);
        ids.addAll(active);
        ids.remove(playerId);
        for (UUID id : ids) {
            PlayerView view = env.playerById(id);
            out.add(new SpeakerEntry(id, view != null ? view.name() : shortId(id),
                    active.contains(id) && !isLocalMuted(id) && !hearingDisabled, false));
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
