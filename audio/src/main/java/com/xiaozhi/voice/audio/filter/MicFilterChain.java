package com.xiaozhi.voice.audio.filter;

import com.xiaozhi.voice.audio.AudioFormat;

/**
 * 麦克风音频处理链。
 *
 * <p>顺序：VAD → AGC → 噪声门。
 *
 * <p>为什么是这个顺序：
 * <ol>
 *   <li><b>VAD 先跑</b>：后面两个都需要知道"这帧是不是人声"，
 *       而且必须用**原始**信号判断——先增益会改变能量，判断失真</li>
 *   <li><b>AGC 其次</b>：只在语音帧上调整，否则会把底噪放大</li>
 *   <li><b>噪声门最后</b>：根据 VAD 结果做淡入淡出，压掉非语音部分</li>
 * </ol>
 *
 * <p>为什么不直接用第三方降噪（如 RNNoise）：需要额外 native 库，
 * 三平台 × 两版本的打包和加载都是负担。当前这套纯 Java 方案
 * 已经能解决"回声环境噪声"和"音量不均"两个主要问题。
 */
public class MicFilterChain {

    private final VoiceActivityDetector vad;
    private final AutoGainControl agc;
    private final NoiseGate gate;

    /**
     * 处理结果。
     *
     * @param isSpeech  是否判定为语音（用于语音激活模式）
     * @param shouldSend 是否值得发送（噪声门已完全关闭时可以省掉这个包）
     */
    public record Result(boolean isSpeech, boolean shouldSend) {
    }

    public MicFilterChain() {
        this.vad = new VoiceActivityDetector();
        this.agc = new AutoGainControl();
        this.gate = new NoiseGate();
    }

    public MicFilterChain(VoiceActivityDetector vad, AutoGainControl agc, NoiseGate gate) {
        this.vad = vad;
        this.agc = agc;
        this.gate = gate;
    }

    /**
     * 处理一帧 PCM（原地修改）。
     *
     * @param pcm 长度为 {@link AudioFormat#FRAME_BYTES} 的 16-bit LE 立体声 PCM
     */
    public Result process(byte[] pcm) { return processConfigured(pcm,100,true); }

    private Result processConfigured(byte[] pcm, int strength, boolean gateIdleFrames) {
        boolean isSpeech = vad.process(pcm);
        agc.process(pcm, isSpeech);
        gate.process(pcm, isSpeech, strength);
        return new Result(isSpeech, !gateIdleFrames || !gate.isFullyClosed());
    }

    /** Recorder-only entrypoint; changing the threshold never resets hangover mid-speech. */
    public Result process(byte[] pcm, int thresholdDb) { return process(pcm,thresholdDb,100,true); }

    public Result process(byte[] pcm, int thresholdDb, int strength, boolean gateIdleFrames) {
        if (thresholdDb != appliedThresholdDb) {
            vad.setManualThresholdDb(thresholdDb);
            appliedThresholdDb = thresholdDb;
        }
        return processConfigured(pcm,strength,gateIdleFrames);
    }

    private int appliedThresholdDb;

    /** 重置全部状态（换设备、重新连接时调用）。 */
    public void reset() {
        vad.reset();
        agc.reset();
        gate.reset();
    }

    public VoiceActivityDetector vad() {
        return vad;
    }

    public AutoGainControl agc() {
        return agc;
    }

    public NoiseGate gate() {
        return gate;
    }

    /** 一次性关闭全部处理（用于"原声"模式）。 */
    public MicFilterChain disableAll() {
        agc.enabled(false);
        gate.enabled(false);
        return this;
    }
}
