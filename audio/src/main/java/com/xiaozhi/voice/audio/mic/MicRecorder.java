package com.xiaozhi.voice.audio.mic;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.OpusEncoder;
import com.xiaozhi.voice.audio.api.SafeCloseable;
import com.xiaozhi.voice.audio.filter.MicFilterChain;
import com.xiaozhi.voice.audio.opus.LwjglOpusEncoder;
import com.xiaozhi.voice.audio.util.ThreadUtil;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 麦克风录音线程：采集 → 滤波 → 编码 → 回调。
 *
 * <p>改编自 MC-U-Team/Voice-Chat 的 {@code MicroRecorder}（Apache-2.0），修改点：
 * <ul>
 *   <li>用 {@link AtomicBoolean} 替代 volatile boolean，保证可见性与关闭同步</li>
 *   <li>关闭时发送静音帧通知对端结束，且不会在已关闭后继续回调</li>
 *   <li>编码结果为空（编码失败）时跳过，不发送空包</li>
 *   <li><b>新增</b>滤波链：VAD + AGC + 噪声门，非语音帧不发包省带宽</li>
 * </ul>
 */
public class MicRecorder implements SafeCloseable {

    private final Microphone microphone;
    private final OpusEncoder encoder;
    private final Consumer<byte[]> packetConsumer;
    private final ExecutorService executor;
    private final AtomicBoolean running = new AtomicBoolean(false);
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
    public void start() {
        if (closed || !running.compareAndSet(false, true)) {
            return;
        }
        filterChain.reset();
        executor.execute(this::loop);
    }

    private void loop() {
        byte[] pcm = new byte[AudioFormat.FRAME_BYTES];
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            if (!microphone.isAvailable()) {
                // 无设备时空转会把 CPU 吃满，这里睡一帧时长
                ThreadUtil.sleep(AudioFormat.FRAME_MILLIS);
                continue;
            }
            microphone.read(pcm);

            MicFilterChain.Result result = filterChain.process(pcm);
            notifySpeechState(result.isSpeech());

            // 非语音帧且不需要保持时间轴 → 直接丢弃，省编码与带宽
            if (!result.shouldSend() && !sendSilenceFrames) {
                continue;
            }

            byte[] opus = encoder.encode(pcm);
            if (opus.length > 0 && running.get()) {
                packetConsumer.accept(opus);
            }
        }
    }

    private void notifySpeechState(boolean speech) {
        if (speech == lastSpeechState) {
            return;
        }
        lastSpeechState = speech;
        Consumer<Boolean> listener = speechStateListener;
        if (listener != null) {
            try {
                listener.accept(speech);
            } catch (RuntimeException ignored) {
                // 监听器出错不能影响录音线程
            }
        }
    }

    /** 停止录音，并向对端发送静音帧表示说话结束。 */
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        microphone.flush();
        // 发送 5 帧静音，确保对端缓冲播放完毕后静音，不残留尾音
        for (int i = 0; i < 5; i++) {
            packetConsumer.accept(encoder.silence());
            ThreadUtil.sleep(AudioFormat.FRAME_MILLIS);
        }
        notifySpeechState(false);
    }

    public boolean isRecording() {
        return running.get();
    }

    /** 当前是否在说话（VAD 判定）。 */
    public boolean isSpeechDetected() {
        return lastSpeechState;
    }

    public MicRecorder onSpeechStateChange(Consumer<Boolean> listener) {
        this.speechStateListener = listener;
        return this;
    }

    /** 是否发送静音帧（默认 false，省带宽）。 */
    public MicRecorder sendSilenceFrames(boolean v) {
        this.sendSilenceFrames = v;
        return this;
    }

    public MicFilterChain filterChain() {
        return filterChain;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        stop();
        executor.shutdownNow();
        encoder.close();
    }
}
