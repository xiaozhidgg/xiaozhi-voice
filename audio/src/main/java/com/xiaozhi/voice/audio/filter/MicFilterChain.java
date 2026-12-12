package com.xiaozhi.voice.audio.filter;

import com.xiaozhi.voice.audio.AudioFormat;

import java.util.function.Supplier;

/**
 * 只用原声决定开麦，再降噪和连续调节增益。按键模式不经过噪声门。
 * 处理、重置和释放串行化，同一个 native handle 不会被并发处理或释放。
 */
public class MicFilterChain implements AutoCloseable {
    private final VoiceActivityDetector vad;
    private final AutoGainControl agc;
    private final NoiseGate gate;
    private final MicDenoiser denoiser;
    private final RumbleFilter rumble = new RumbleFilter();
    private int appliedThresholdDb;
    private boolean disabled, closed, filtering, aiEnabled;
    private volatile String backend = "Idle";

    /** isSpeech 含 VAD 挂起期；shouldSend 还包含门淡出期和强制直通。 */
    public record Result(boolean isSpeech, boolean shouldSend) { }

    public MicFilterChain() {
        this(new VoiceActivityDetector(), new AutoGainControl(), new NoiseGate());
    }

    public MicFilterChain(VoiceActivityDetector vad, AutoGainControl agc, NoiseGate gate) {
        this(vad, agc, gate, RnnoiseNative::open, SpeexNative::open);
    }

    MicFilterChain(VoiceActivityDetector vad, AutoGainControl agc, NoiseGate gate,
                   Supplier<MicDenoiser.Inference> ai, Supplier<MicDenoiser.Inference> standard) {
        this.vad = vad;
        this.agc = agc;
        this.gate = gate;
        this.denoiser = new MicDenoiser(ai, standard);
    }

    /** 切换时释放模型状态和延迟帧；只在下一帧有效采集时尝试加载。 */
    public synchronized void setAiEnabled(boolean enabled) {
        if (closed || aiEnabled == enabled) return;
        aiEnabled = enabled;
        reset();
    }

    /** 原地处理一帧 48 kHz、20 ms、16-bit LE 立体声 PCM。 */
    public synchronized Result process(byte[] pcm) {
        return processConfigured(pcm, 100, true, null);
    }

    public Result process(byte[] pcm, int thresholdDb) {
        return process(pcm, thresholdDb, 100, true);
    }

    public Result process(byte[] pcm, int thresholdDb, int strength, boolean gateIdleFrames) {
        return process(pcm, thresholdDb, strength, gateIdleFrames, null);
    }

    /** preGate 可空，否则传入独立等长缓冲，接收降噪后、噪声门前的预录音频。 */
    public synchronized Result process(byte[] pcm, int thresholdDb, int strength, boolean gateIdleFrames,
                                       byte[] preGate) {
        if (preGate != null && (preGate == pcm || preGate.length != pcm.length)) {
            throw new IllegalArgumentException("preGate must be a separate buffer of the same length");
        }
        if (thresholdDb != appliedThresholdDb) {
            vad.setManualThresholdDb(thresholdDb);
            appliedThresholdDb = thresholdDb;
        }
        return processConfigured(pcm, strength, gateIdleFrames, preGate);
    }

    private Result processConfigured(byte[] pcm, int strength, boolean gateIdleFrames, byte[] preGate) {
        if (closed) {
            PcmStats.clear(pcm);
            if (preGate != null) PcmStats.clear(preGate);
            return new Result(false, false);
        }
        strength = disabled ? 0 : Math.max(0, Math.min(100, strength));
        // 兼容直接调用的短 PCM；非标准帧绝不送给 native，也不跨间断复用历史。
        boolean standard = strength > 0 && pcm.length == AudioFormat.FRAME_BYTES;
        if (filtering && !standard) {
            denoiser.reset();
            rumble.reset();
            agc.reset();
        }
        filtering = standard;
        boolean speech = vad.process(pcm, !disabled && gateIdleFrames && !gate.isFullyClosed());
        // 起音还没达到开麦帧数时就保护预录。PTT 的弱音也不受自动开麦阈值限制。
        if (standard) {
            if (!speech && vad.isolatedClick()) limitClick(pcm, strength);
            denoiser.process(pcm, strength, aiEnabled, speech || vad.voiceLike());
            if (!denoiser.backend().equals("Java")) rumble.process(pcm, strength);
        }
        backend = strength == 0 ? "Off" : denoiser.backend();
        if (strength > 0) agc.processContinuous(pcm, speech && vad.hasSpeechEvidence() && denoiser.allowBoost());
        if (preGate != null) System.arraycopy(pcm, 0, preGate, 0, pcm.length);
        // 按键模式跳过音量门本身，而不只是放行已经被清零的数据包。
        // 自动开麦淡出过程中遇到起音，马上恢复，不必等足两帧才重新放大。
        if (gateIdleFrames) {
            boolean reopen = vad.hasSpeechEvidence() && !gate.isFullyClosed();
            gate.process(pcm, speech || reopen, strength);
        }
        return new Result(speech, !gateIdleFrames || !gate.isFullyClosed());
    }

    // 仅处理话段外孤立的高峰值采样。保留低电平部分，不因一个按键压低整块人声。
    private static void limitClick(byte[] pcm, int strength) {
        for (int i = 0; i < PcmStats.sampleCount(pcm); i++) {
            int x = PcmStats.sample(pcm, i);
            int limited = Math.max(-1800, Math.min(1800, x));
            if (x != limited) PcmStats.writeSample(pcm, i, (short) (x + (limited - x) * strength / 100));
        }
    }

    /** 诊断只读最近一次处理状态，不在 UI 线程触发原生库加载。 */
    public String noiseBackend() { return backend; }

    /** 更换设备、录音会话或隐私边界时清除所有音频历史。 */
    public synchronized void reset() {
        denoiser.reset();
        rumble.reset();
        filtering = false;
        vad.reset();
        agc.reset();
        gate.reset();
        backend = closed ? "Closed" : disabled ? "Off" : "Idle";
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        reset();
    }

    public VoiceActivityDetector vad() { return vad; }
    public AutoGainControl agc() { return agc; }
    public NoiseGate gate() { return gate; }

    /** 保留 VAD 指示，但不修改 PCM、不因噪声门停发。 */
    public synchronized MicFilterChain disableAll() {
        disabled = true;
        agc.enabled(false);
        gate.enabled(false);
        reset();
        return this;
    }
}
