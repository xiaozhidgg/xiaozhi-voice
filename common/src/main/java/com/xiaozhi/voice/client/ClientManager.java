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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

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
 * <p>线程模型：按键和渲染帧调用 {@link #onVoiceInput()}；UDP 收包合并唤醒主线程播放。
 * {@link #tick()} 负责位置同步、保活、重连和两条快路径的兜底。三者都在客户端主线程执行。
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
    /** 防止持续收包时主线程的任务队列永远跑不空；超额帧由 tick 批量接管。 */
    static final int MAX_PLAYBACK_WAKEUPS_PER_TICK = 16;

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
    private volatile int playbackWakeups; // 仅主线程写，接收线程读
    private final ClientVoiceSettings localSettings = new ClientVoiceSettings();
    private volatile boolean microphoneMuted, hearingDisabled;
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
    private final SpeakerDecoders speakerDecoders;
    private long nextDecoderWarningAt;
    private Microphone microphone;
    private volatile MicRecorder recorder;
    private volatile MicRecorder testRecorder;

    // 说话状态
    private volatile boolean talking;
    private volatile boolean whispering;
    private boolean whisperReported;

    // 定时
    private long lastKeepAlive, keepAliveGraceUntil;
    private long nextReconnectAt;
    private long authDeadline;
    private long reconnectDelay = RECONNECT_BASE_MS;

    public ClientManager(ClientEnvironment env, UUID playerId) {
        this(env, playerId, System::currentTimeMillis);
    }

    ClientManager(ClientEnvironment env, UUID playerId, LongSupplier clock) {
        this(env, playerId, clock, new SpeakerDecoders(LwjglOpusDecoder::new));
    }

    ClientManager(ClientEnvironment env, UUID playerId, LongSupplier clock, SpeakerDecoders speakerDecoders) {
        this.speakerDecoders = speakerDecoders;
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
            microphone = new Microphone(localSettings.inputDevice().isEmpty() ? null : localSettings.inputDevice());
            recorder = createCapture(microphone);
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
        disconnectVoice();
        saveClientSettings();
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
        speakerDecoders.clear();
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
            disconnectVoice();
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
        long previousInterval = keepAliveInterval();
        this.config = newConfig;
        configureEncoder(recorder);
        configureEncoder(testRecorder);
        long interval = keepAliveInterval();
        if (state == State.CONNECTED && interval < previousInterval) {
            long now = clock.getAsLong();
            lastKeepAlive = now - interval; // 下一 tick 立即发，勿等旧周期。
            // syncState 在发心跳之前执行。仅保护旧阈值内的连接，且不超过原超时期限。
            long remaining = receiveTimeout(previousInterval) - voiceClient.millisSinceLastReceive();
            if (receiveTimeout(interval) < receiveTimeout(previousInterval) && remaining > 0) {
                keepAliveGraceUntil = now + Math.min(CONNECTION_TIMEOUT_MS, remaining);
            }
        }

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
            clearPlayback();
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

    private void clearPlayback() {
        speakerDecoders.clear();
        if (audioEngine != null) audioEngine.clearSources();
    }

    private void removeSpeaker(UUID id) {
        speakerDecoders.remove(id);
        if (audioEngine != null) audioEngine.remove(id);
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
        voiceClient = createVoiceClient(playerId);
        installPlaybackWakeup(voiceClient);
        try {
            voiceClient.connect(voiceAddress, secret);
            // 密钥一次性，用掉就清空，重连要重新申请
            secret = null;
        } catch (IOException e) {
            LOG.error("连接语音服务失败", e);
            connectionFailed("无法连接语音服务");
        }
    }

    VoiceClient createVoiceClient(UUID id) { return new VoiceClient(id); }

    private void installPlaybackWakeup(VoiceClient link) {
        playbackWakeups = 0;
        Thread main = Thread.currentThread();
        AtomicBoolean pending = new AtomicBoolean();
        Runnable play = () -> {
            // 错误地内联到接收线程的实现退回 tick，绝不在该线程访问游戏或 OpenAL。
            if (Thread.currentThread() != main || voiceClient != link) return;
            playbackWakeups++;
            // 先释放再取队列快照：消费期间到达的新帧仍能唤醒一次，主线程不递归投递。
            pending.set(false);
            if (!link.isConnected() || env.localPlayer() == null) return;
            playIncoming(link);
        };
        link.onAudioReady(() -> {
            if (voiceClient != link || !pending.compareAndSet(false, true)) return;
            if (playbackWakeups >= MAX_PLAYBACK_WAKEUPS_PER_TICK) {
                pending.set(false);
                return;
            }
            try {
                env.scheduleVoiceTask(play);
            } catch (RuntimeException unavailable) {
                pending.set(false);
                LOG.debug("提交语音播放任务失败，等待 tick", unavailable);
            }
        });
    }

    private void disconnectVoice() {
        keepAliveGraceUntil = lastKeepAlive = 0;
        stopCapture();
        clearPlayback();
        whisperReported = false;
        whispering = false;
        if (captions != null) captions.reset();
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

    /**
     * 主线程在按键变化和每帧调用。只读平台过滤后的按键（含界面、失焦），
     * 不推进握手、重连、保活或音频设备维护。
     */
    public void onVoiceInput() {
        if (state != State.CONNECTED) return;
        if (voiceClient == null || !voiceClient.isConnected() || env.localPlayer() == null) {
            if (whisperReported || talking || isMicrophoneTesting() || recorder != null && recorder.isRecording()) {
                stopCapture();
                whisperReported = whispering = false;
            }
            return;
        }
        updateTalking();
    }

    // ── 主线程 tick ─────────────────────────────────────────

    /**
     * 每 tick 调用（建议 20 TPS，即每 50ms）。
     *
     * <p>这个方法是客户端语音的驱动核心：播放音频、同步位置、检测按键、
     * 发送保活、处理重连。
     */
    public void tick() {
        playbackWakeups = 0;
        if (env.localPlayer() == null) {
            // 不在世界里，停止一切
            if (state != State.DISCONNECTED || isMicrophoneTesting() || hasCaptionMicTest()) {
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
        speakerDecoders.expire(now);
        playIncoming(voiceClient);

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
            disconnectVoice();
            env.notifyPlayer("语音连接已断开");
            scheduleReconnect(RECONNECT_BASE_MS);
        }

        // 超时检测
        if (state == State.CONNECTED && now >= keepAliveGraceUntil
                && voiceClient.millisSinceLastReceive() > receiveTimeout(keepAliveInterval())) {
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

    private void playIncoming(VoiceClient link) {
        link.drainLoopback(frame -> {
            var packet = frame.packet();
            long elapsed = frame.receivedNanos() - packet.sentNanos();
            if (monitor == Monitor.SERVER && packet.token() == monitorToken && elapsed >= 0 && elapsed <= 2_000_000_000L) {
                echoRttMs = elapsed / 1_000_000L;
                playMonitor(packet.opus());
            }
        });
        link.drainIncoming(this::playSound);
    }

    void playSound(UdpSoundPacket sound) {
        if (audioEngine == null) {
            return;
        }
        // 本地静音
        if (hearingDisabled || isLocalMuted(sound.speakerId()) || localSettings.playbackMultiplier(sound.speakerId()) == 0) {
            return;
        }
        PlayerView speaker = sound.fromGroup() ? null : env.playerById(sound.speakerId());
        var position = sound.fromGroup() ? env.cameraPosition() : speaker == null ? null : speaker.position();
        if (position == null) {
            if (localSettings.debug()) sourcesMissing++;
            return;
        }
        CaptionSettings.Channel channel = CaptionSettings.Channel.of(sound.fromGroup(), sound.whisper());
        if (captions != null && !isMicrophoneTesting() && !playerId.equals(sound.speakerId()) &&
                (sound.fromGroup() ? audioEngine.groupGain(sound.speakerId()) : audioEngine.effectiveGain(sound.speakerId(),position,sound.maxDistance())) > 0) {
            captions.audio(sound.speakerId(),channel,sound.opusData());
        }
        long now = clock.getAsLong();
        byte[] pcm;
        try {
            pcm = speakerDecoders.decode(sound.speakerId(), sound.opusData(), now);
        } catch (RuntimeException | LinkageError error) {
            removeSpeaker(sound.speakerId());
            if (now >= nextDecoderWarningAt) {
                nextDecoderWarningAt = now + 5_000;
                LOG.warn("语音解码器不可用，稍后重试", error);
            }
            return;
        }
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
        updateWhisper();
        if (!canCapture() || voiceClient == null || isMicrophoneTesting()) {
            talking = false;
            return;
        }

        boolean voiceActivated = "VOICE_ACTIVITY".equals(effectiveActivation());
        recorder.setVadThresholdDb(voiceActivated ? localSettings.activationThresholdDb() : 0);
        recorder.setPrerollEnabled(voiceActivated);

        if (voiceActivated) {
            // 录音常开，是否"在说话"完全由 VAD 决定
            if (!recorder.isRecording()) {
                recorder.start();
            }
            talking = recorder.isSpeechDetected();
        } else {
            boolean shouldTalk = env.isPushToTalkDown();
            if (shouldTalk && !recorder.isRecording()) recorder.start();
            if (!shouldTalk && recorder.isRecording()) recorder.stop();
            talking = shouldTalk && recorder.isRecording();
        }
    }

    MicRecorder createRecorder(Microphone input, Consumer<byte[]> sink) {
        return new MicRecorder(input, sink);
    }

    private void configureEncoder(MicRecorder capture) {
        ConfigSnapshot snapshot = config;
        if (capture != null && snapshot != null) capture.configureEncoder(snapshot.codec(), snapshot.mtuSize());
    }

    private MicRecorder createCapture(Microphone input) {
        // 按录音器身份路由。即使测试帧在切换设备或结束测试后晚到，也不会发给其他玩家。
        class Sink implements Consumer<byte[]> {
            final MicRecorder source = createRecorder(input, this);

            @Override public void accept(byte[] opus) {
                VoiceClient link = voiceClient;
                boolean groupOnly = currentGroup != null;
                if (microphoneMuted || !source.isRecording()) return;
                if (source == testRecorder) {
                    onTestPacket(source, link, opus);
                } else if (source == recorder && !isMicrophoneTesting() && link != null && link.isConnected()) {
                    link.sendMic(opus, whispering, groupOnly);
                    audioSent.incrementAndGet();
                }
            }
        }
        MicRecorder capture = new Sink().source;
        configureEncoder(capture);
        capture.setInputVolume(localSettings.microphoneVolume());
        configureNoise(capture);
        return capture;
    }

    private void onTestPacket(MicRecorder source, VoiceClient link, byte[] opus) {
        LiveCaptions trial = captionMicTest;
        Monitor active = monitor;
        long token = monitorToken;
        if (source != testRecorder || microphoneMuted) return;
        if (captionMicActive && trial != null) {
            trial.audio(playerId, CaptionSettings.Channel.NEARBY, opus);
            return;
        }
        if (active == Monitor.LOCAL) {
            if (!localMonitor.offer(opus)) { localMonitor.poll(); localMonitor.offer(opus); }
        } else if (active == Monitor.SERVER && link != null && loopbackSupported) {
            link.sendLoopback(opus, token);
        }
    }

    private long keepAliveInterval() {
        ConfigSnapshot cfg = config;
        return cfg == null ? 1000L : Math.max(200L, Math.min(10_000L, cfg.keepAlive()));
    }

    private static long receiveTimeout(long interval) {
        return Math.max(CONNECTION_TIMEOUT_MS, 3 * interval);
    }

    public ClientVoiceSettings clientSettings() { return localSettings; }
    public List<LiveCaptions.Line> captionLines() { return captions == null ? List.of() : captions.lines(); }
    public List<LiveCaptions.Line> screenCaptions() {
        var current = captions;
        return current == null || hearingDisabled || localSettings.masterVolume() == 0
                ? List.of() : current.screenLines();
    }
    public void configureScreenCaptions(CaptionSettings.Retention retention) {
        var settings = localSettings.captions();
        settings.setRetention(retention);
        localSettings.markCaptionsDirty();
        if (captions != null) captions.configureScreen(settings.display().screen(), retention);
    }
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
                captions.configureScreen(settings.display().screen(), settings.retention());
                captions.pause(hearingDisabled || localSettings.masterVolume() == 0);
            } catch (RuntimeException | LinkageError error) { env.notifyError("实时字幕初始化失败"); }
        }
    }
    public void setMasterVolume(int value) {
        localSettings.setMasterVolume(value);
        if (localSettings.masterVolume() == 0) clearPlayback();
        if (captions != null) captions.pause(hearingDisabled || localSettings.masterVolume() == 0);
    }
    public void setPlayerVolume(UUID id,int value) {
        localSettings.setPlayerVolume(id,value);
        boolean silent = localSettings.playerVolume(id) == 0 || isLocalMuted(id);
        if (silent) removeSpeaker(id);
        if (captions != null) captions.mute(id, silent);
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
        try { capture = createCapture(next); }
        catch (RuntimeException | LinkageError e) { next.close(); return false; }
        stopCapture();
        if (recorder != null) recorder.close();
        if (microphone != null) microphone.close();
        microphone = next;
        recorder = capture;
        refreshMicMeter();
        localSettings.setInputDevice(name);
        return true;
    }
    public boolean selectOutputDevice(String name) {
        if (!name.isEmpty() && !outputDevices().contains(name)) return false;
        SpatialAudioEngine next;
        try { next = SpatialAudioEngine.create(audioEngine == null ? Attenuation.LINEAR : audioEngine.attenuation(), name); }
        catch (RuntimeException | LinkageError e) { LOG.warn("切换语音输出失败", e); return false; }
        closeCaptionMicTest();
        setMicrophoneTest(false);
        if (audioEngine != null) audioEngine.close();
        audioEngine = next;
        audioEngine.setPlayerGain(localSettings::playbackMultiplier);
        liveOutputDevice = name;
        localSettings.setOutputDevice(name);
        return true;
    }

    /** 设置界面显示当前采集链的实际降噪后端；测试期间优先显示测试录音器。 */
    public String noiseBackend() {
        if (localSettings.effectiveNoiseStrength() == 0) return "Off";
        MicRecorder capture = activeRecorder();
        return capture == null ? "Idle" : capture.filterChain().noiseBackend();
    }

    public void setNoiseSuppression(boolean enabled,int strength) {
        localSettings.setNoiseSuppression(enabled,strength);
        configureNoise(recorder);
        configureNoise(testRecorder);
    }

    public void setAiNoiseSuppression(boolean enabled) {
        localSettings.setAiNoiseSuppression(enabled);
        configureNoise(recorder);
        configureNoise(testRecorder);
    }

    private void configureNoise(MicRecorder capture) {
        if (capture == null) return;
        capture.setNoiseStrength(localSettings.effectiveNoiseStrength());
        capture.setAiEnabled(localSettings.aiNoiseSuppression());
    }

    public void setMicrophoneVolume(int percent) {
        localSettings.setMicrophoneVolume(percent);
        if (localSettings.microphoneVolume() == 0) stopCapture();
        if (recorder != null) recorder.setInputVolume(localSettings.microphoneVolume());
        if (testRecorder != null) testRecorder.setInputVolume(localSettings.microphoneVolume());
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
        MicRecorder capture = activeRecorder();
        if (capture != null) capture.setInputMeter(localSettings.debug() || isMicrophoneTesting() ? frame -> {
            if (capture != activeRecorder()) return;
            micLevel = AudioUtil.measurePcm(frame, 1F);
            micLevelAt = System.currentTimeMillis();
            var measurement = calibration;
            if (measurement != null) measurement.record(capture.rawRmsDbfs());
        } : null);
    }

    private MicRecorder activeRecorder() {
        MicRecorder test = testRecorder;
        return test == null ? recorder : test;
    }

    private boolean canCapture() {
        return recorder != null && !microphoneMuted && localSettings.microphoneVolume() > 0;
    }

    private void stopCapture() {
        closeCaptionMicTest();
        setMicrophoneTest(false);
        if (recorder != null) recorder.stop();
        talking = false;
        micLevelAt = 0;
    }

    public boolean isMicrophoneTesting() { return testRecorder != null; }

    /** 测试单独使用一个编码器和回调，与正常发言互斥；结束后由下次按键检查恢复发言。 */
    public boolean setMicrophoneTest(boolean enabled) {
        if (enabled == isMicrophoneTesting()) return enabled;
        if (enabled) {
            if (!canCapture()) return false;
            // 上一次校准的终态只供界面读取，勿让它结束新测试。
            if (calibration != null && (calibration.stage() == MicrophoneCalibration.Stage.READY
                    || calibration.stage() == MicrophoneCalibration.Stage.FAILED)) calibration = null;
            recorder.stop();
            talking = false;
            try {
                testRecorder = createCapture(microphone);
                boolean voiceActivated = "VOICE_ACTIVITY".equals(effectiveActivation());
                testRecorder.setVadThresholdDb(voiceActivated ? localSettings.activationThresholdDb() : 0);
                // 试听与实际发言走同一条门控路径；字幕测试仍须检测句间停顿。
                testRecorder.setPrerollEnabled(captionMicActive || voiceActivated);
                refreshMicMeter();
                testRecorder.start();
                if (testRecorder.isRecording()) return true;
            } catch (RuntimeException | LinkageError failure) {
                LOG.warn("启动麦克风测试失败", failure);
            }
        }
        MicRecorder test = testRecorder;
        testRecorder = null;
        if (test != null) test.close();
        if (captionMicActive) {
            captionMicActive = false;
            if (captionMicTest != null) captionMicTest.finishInput();
        }
        monitor = Monitor.NONE;
        monitorToken = 0;
        localMonitor.clear();
        if (monitorDecoder != null) { monitorDecoder.close(); monitorDecoder = null; }
        if (audioEngine != null) audioEngine.remove(playerId);
        if (calibration != null) calibration.fail();
        refreshMicMeter();
        micLevelAt = 0;
        return false;
    }

    public Monitor monitor() { return monitor; }
    public long echoRttMs() { return echoRttMs; }
    public boolean canUseServerMonitor() {
        return loopbackSupported && canCapture() && voiceClient != null && voiceClient.isConnected();
    }
    public boolean startMonitor(Monitor mode) {
        setMicrophoneTest(false);
        calibration = null;
        if (mode == Monitor.NONE || !canCapture() || audioEngine == null || (mode == Monitor.SERVER && !canUseServerMonitor())) return false;
        try { monitorDecoder = new LwjglOpusDecoder(); }
        catch (RuntimeException | LinkageError failure) { return false; }
        monitor = mode;
        monitorToken = System.nanoTime();
        echoRttMs = -1;
        monitorDeadline = clock.getAsLong() + 20_000;
        return setMicrophoneTest(true);
    }
    public boolean startCalibration() {
        setMicrophoneTest(false);
        if (!canCapture()) return false;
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
        if (microphoneMuted) stopCapture();
    }
    public void toggleHearingDisabled() {
        hearingDisabled = !hearingDisabled;
        if (captions != null) captions.pause(hearingDisabled || localSettings.masterVolume() == 0);
        if (hearingDisabled) clearPlayback();
    }

    private void serviceMicrophoneTools(long now) {
        if (captionMicActive && now>=captionMicDeadline) stopCaptionMicCapture();
        if (!isMicrophoneTesting()) return;
        var measurement = calibration;
        if (!canCapture() || !testRecorder.isRecording()
                || ((monitor != Monitor.NONE || measurement != null) && now >= monitorDeadline)
                || monitor == Monitor.SERVER && !canUseServerMonitor()
                || measurement != null && (measurement.stage() == MicrophoneCalibration.Stage.READY || measurement.stage() == MicrophoneCalibration.Stage.FAILED)) {
            setMicrophoneTest(false);
            return;
        }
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
        MicRecorder capture = activeRecorder();
        return new Diagnostics(state, effectiveActivation(), isMicrophoneTesting(), localSettings.masterVolume(), localSettings.microphoneVolume(),
                localSettings.activationThresholdDb(), now - micLevelAt < 400 && capture != null ? capture.rawRmsDbfs() : -96,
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
        if (muted) removeSpeaker(speakerId);
        saveClientSettings();
    }

    public boolean isLocalMuted(UUID speakerId) {
        return localSettings.isMuted(speakerId);
    }

    /** v2 状态包无 talking 字段。每次连接同步一次，之后只发耳语边沿，松键也必须立即送达。 */
    void updateWhisper() {
        boolean down = !microphoneMuted && localSettings.microphoneVolume() > 0 && !isMicrophoneTesting() && env.isWhisperDown();
        if (whisperReported && whispering == down) return;
        whispering = down;
        whisperReported = true;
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
            if (recorder != null && !java.util.Objects.equals(currentGroup == null ? null : currentGroup.id(), next == null ? null : next.id())) {
                // 退组/换组时连设备缓冲一起切断，避免旧组发言在下一帧变成附近语音。
                recorder.stop();
                talking = false;
            }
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
        return speakerDecoders.activeSpeakers(clock.getAsLong(), limit);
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
        return com.xiaozhi.voice.protocol.Protocol.modVersion();
    }
}
