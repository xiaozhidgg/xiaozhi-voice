package com.xiaozhi.voice.audio.mic;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.OpusEncoder;
import com.xiaozhi.voice.audio.api.SafeCloseable;
import com.xiaozhi.voice.audio.filter.MicFilterChain;
import com.xiaozhi.voice.audio.opus.LwjglOpusEncoder;
import com.xiaozhi.voice.audio.util.ThreadUtil;
import com.xiaozhi.voice.audio.util.AudioUtil;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 麦克风录音线程：采集 → 滤波 → 编码 → 回调。
 *
 * <p>改编自 MC-U-Team/Voice-Chat 的 {@code MicroRecorder}（Apache-2.0），修改点：
 * <ul>
 *   <li>串行化启停与关闭，采集线程按会话代数丢弃过期帧</li>
 *   <li>停止时异步释放底层线路，不等待录音线程或发送尾部静音包</li>
 *   <li>编码结果为空（编码失败）时跳过，不发送空包</li>
 *   <li><b>新增</b>滤波链：VAD + AGC + 噪声门，非语音帧不发包省带宽</li>
 * </ul>
 */
public class MicRecorder implements SafeCloseable {

    private final Microphone microphone;
    private final OpusEncoder encoder;
    private final Consumer<byte[]> packetConsumer;
    private final ExecutorService executor;
    private volatile boolean running;
    private volatile long generation;
    private record EncoderSettings(String codec, int mtuSize) { }
    private volatile EncoderSettings requestedSettings;
    private EncoderSettings appliedSettings; // 只由录音线程读写
    private final AtomicLong prerollEpoch = new AtomicLong();
    private volatile boolean prerollEnabled;
    private final MicFilterChain filterChain;

    /**
     * 静音帧是否也发送。
     *
     * <p>默认 false：不说话时完全不发，省带宽（语音从 ~400kbps 降到实际说话时才占）。
     * 对端靠"没数据就停播"处理间隙，下一个语音包到达时继续，类似电话。
     *
     * <p>设为 true 则保持时间轴连续（每帧都发，包括静音），
     * 代价是静音时也有约 20kbps 的固定开销。
     */
    private volatile boolean sendSilenceFrames = false;

    /** 语音状态变化回调（用于 UI 指示"正在说话"）。 */
    private volatile Consumer<Boolean> speechStateListener;
    private volatile Consumer<byte[]> inputMeter;
    private volatile int inputVolume = 100;
    private volatile int vadThresholdDb;
    private volatile int noiseStrength = 100;
    private volatile int rawRmsDbfs = -96;

    private volatile boolean closed;
    private volatile boolean lastSpeechState;

    public MicRecorder(Microphone microphone, Consumer<byte[]> packetConsumer) {
        this(microphone, packetConsumer, new LwjglOpusEncoder(), new MicFilterChain());
    }

    public MicRecorder(Microphone microphone, Consumer<byte[]> packetConsumer, OpusEncoder encoder) {
        this(microphone, packetConsumer, encoder, new MicFilterChain());
    }

    public MicRecorder(Microphone microphone, Consumer<byte[]> packetConsumer,
                       OpusEncoder encoder, MicFilterChain filterChain) {
        this.microphone = microphone;
        this.packetConsumer = packetConsumer;
        this.encoder = encoder;
        this.filterChain = filterChain;
        this.executor = Executors.newSingleThreadExecutor(
                ThreadUtil.daemonFactory("xiaozhi-voice-mic"));
    }

    /** 开始录音。重复调用无副作用。 */
    public synchronized void start() {
        if (closed || running || inputVolume == 0) return;
        long recording = ++generation;
        running = true;
        executor.execute(() -> {
            synchronized (this) {
                if (!isCurrent(recording)) return;
                microphone.resume();
            }
            try {
                loop(recording);
            } finally {
                // 设备异常或回调抛错也要释放线路；过时任务不可停止下一轮录音。
                synchronized (this) {
                    if (isCurrent(recording)) stop();
                }
            }
        });
    }

    /** 同时发布模式和负载上限。原生编码器始终只在录音线程配置、重置和使用。 */
    public void configureEncoder(String codec, int mtuSize) {
        EncoderSettings next = new EncoderSettings(codec, mtuSize);
        if (!next.equals(requestedSettings)) requestedSettings = next;
    }

    private void loop(long recording) {
        if (!isCurrent(recording)) return;
        filterChain.reset();
        encoder.reset();
        byte[] pcm = new byte[AudioFormat.FRAME_BYTES];
        byte[] raw = new byte[AudioFormat.FRAME_BYTES];
        VoicePreroll preroll = new VoicePreroll();
        long epoch = prerollEpoch.get();
        while (isCurrent(recording) && !Thread.currentThread().isInterrupted()) {
            if (!microphone.isAvailable()) {
                // 无设备时空转会把 CPU 吃满，这里睡一帧时长
                ThreadUtil.sleep(AudioFormat.FRAME_MILLIS);
                continue;
            }
            long currentEpoch = prerollEpoch.get();
            if (epoch != currentEpoch) {
                preroll.clear();
                microphone.flush();
                encoder.reset();
                epoch = currentEpoch;
            }
            if (!microphone.tryRead(pcm)) {
                ThreadUtil.sleep(3);
                continue;
            }
            if (!isCurrent(recording)) break;
            if (currentEpoch != prerollEpoch.get()) continue;
            boolean keepOnset = prerollEnabled && inputVolume > 0;
            if (keepOnset) System.arraycopy(pcm, 0, raw, 0, pcm.length);
            int suppression = noiseStrength;
            MicFilterChain.Result result = filterChain.process(pcm, vadThresholdDb, suppression,
                    suppression > 0 || prerollEnabled);
            Consumer<byte[]> meter = inputMeter;
            if (!isCurrent(recording) || currentEpoch != prerollEpoch.get()) continue;
            if (meter != null) rawRmsDbfs = filterChain.vad().lastRmsDbfs();
            int volume = inputVolume;
            // Apply the user's linear gain after VAD and AGC, so AGC cannot undo the slider.
            AudioUtil.changeVolume(pcm, volume * 100);
            if (meter != null) meter.accept(pcm);
            updateSpeechState(recording, volume > 0 && result.isSpeech());
            if (volume == 0 || currentEpoch != prerollEpoch.get()) { preroll.clear(); continue; }

            if (!result.shouldSend() && !sendSilenceFrames) {
                if (keepOnset) preroll.add(raw);
                continue;
            }
            if (keepOnset && result.isSpeech()) preroll.drain(frame -> {
                AudioUtil.changeVolume(frame, volume * 100);
                sendFrame(frame, recording, currentEpoch);
            });
            else preroll.clear();
            sendFrame(pcm, recording, currentEpoch);
        }
        preroll.clear();
        java.util.Arrays.fill(raw, (byte) 0);
    }

    private boolean isCurrent(long recording) { return running && generation == recording; }

    private void sendFrame(byte[] pcm, long recording, long epoch) {
        if (!isCurrent(recording) || epoch != prerollEpoch.get()) return;
        EncoderSettings settings = requestedSettings;
        if (settings != null && settings != appliedSettings) {
            encoder.configure(settings.codec(), settings.mtuSize());
            appliedSettings = settings;
        }
        byte[] opus = encoder.encode(pcm);
        if (opus.length > 0 && isCurrent(recording) && epoch == prerollEpoch.get()
                && settings == requestedSettings) packetConsumer.accept(opus);
    }

    public void setPrerollEnabled(boolean enabled) {
        if (prerollEnabled != enabled) { prerollEnabled = enabled; discardPreroll(); }
    }
    public void discardPreroll() { prerollEpoch.incrementAndGet(); }

    private void updateSpeechState(long recording, boolean speech) {
        synchronized (this) {
            if (!isCurrent(recording) || speech == lastSpeechState) return;
            lastSpeechState = speech;
        }
        notifySpeechState(speech);
    }

    private void notifySpeechState(boolean speech) {
        Consumer<Boolean> listener = speechStateListener;
        if (listener != null) {
            try {
                listener.accept(speech);
            } catch (RuntimeException ignored) {
                // 监听器出错不能影响录音线程
            }
        }
    }

    /** Listener drains queued frames naturally; do not block the Minecraft thread with silence. */
    public synchronized void stop() {
        if (!running) return;
        running = false;
        generation++;
        discardPreroll();
        microphone.pause();
        rawRmsDbfs = -96;
        if (lastSpeechState) {
            lastSpeechState = false;
            executor.execute(() -> notifySpeechState(false));
        }
    }

    public boolean isRecording() {
        return running;
    }

    /** 当前是否在说话（VAD 判定）。 */
    public boolean isSpeechDetected() {
        return lastSpeechState;
    }

    public MicRecorder onSpeechStateChange(Consumer<Boolean> listener) {
        this.speechStateListener = listener;
        return this;
    }

    public void setInputMeter(Consumer<byte[]> listener) { inputMeter = listener; }

    public synchronized void setInputVolume(int volume) {
        inputVolume = Math.max(0, Math.min(150, volume));
        if (inputVolume == 0) stop();
    }
    public void setVadThresholdDb(int db) { vadThresholdDb = db; }
    public void setNoiseStrength(int strength) { noiseStrength = Math.max(0, Math.min(100, strength)); }
    public int rawRmsDbfs() { return rawRmsDbfs; }

    /** 是否发送静音帧（默认 false，省带宽）。 */
    public MicRecorder sendSilenceFrames(boolean v) {
        this.sendSilenceFrames = v;
        return this;
    }

    public MicFilterChain filterChain() {
        return filterChain;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        stop();
        executor.execute(encoder::close);
        executor.shutdown();
    }
}
