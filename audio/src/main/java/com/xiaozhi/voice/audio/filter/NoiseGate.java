package com.xiaozhi.voice.audio.filter;

/**
 * 噪声门。
 *
 * <p>不说话时把音频压到静音，避免把风扇声、键盘声传给队友。
 *
 * <p>关键点：**不能直接清零**。从有声到零的突变会产生"咔哒"声，
 * 听感上像爆音。这里用平滑淡出（约 20 帧 ≈ 400ms）过渡到静音。
 *
 * <p>开启快、关闭慢：说话时立刻打开（否则第一个字会被吃掉），
 * 停止时缓慢淡出（避免字尾被截断）。
 */
public class NoiseGate {

    /** 完全打开时的增益。 */
    private static final double OPEN = 1.0;
    /** 完全关闭时的增益。 */
    private static final double CLOSED = 0.0;
    /** 低于此增益直接清零，省掉无意义的乘法。 */
    private static final double SILENCE_THRESHOLD = 0.001;

    /** 打开速度（大 = 快）。1 帧内基本完全打开。 */
    private double attackRate = 0.7;
    /** 关闭速度（小 = 慢）。约 24 帧（480ms）淡出到静音。 */
    private double releaseRate = 0.25;

    private double currentGain = CLOSED;
    private boolean enabled = true;

    /**
     * 处理一帧。
     *
     * @param pcm      16-bit LE PCM，原地修改
     * @param isSpeech 该帧是否判定为语音
     */
    public void process(byte[] pcm, boolean isSpeech) { process(pcm,isSpeech,100); }

    public void process(byte[] pcm, boolean isSpeech, int strength) {
        if (!enabled) {
            return;
        }
        double target = isSpeech ? OPEN : CLOSED;
        double rate = target > currentGain ? attackRate : releaseRate;
        currentGain = currentGain * (1 - rate) + target * rate;

        if (currentGain < SILENCE_THRESHOLD) currentGain = CLOSED;
        double gain = 1.0 - (Math.max(0, Math.min(100, strength))/100.0)*(1.0-currentGain);
        if (gain < SILENCE_THRESHOLD) PcmStats.clear(pcm);
        else if (gain < 0.999) PcmStats.scale(pcm, gain);
        // currentGain ≈ 1.0 时不做任何处理，省一次遍历
    }

    /** 当前门增益（调试用）。 */
    public double currentGain() {
        return currentGain;
    }

    /** 是否已经完全关闭（可用作"是否该发包"的判断）。 */
    public boolean isFullyClosed() {
        return currentGain < SILENCE_THRESHOLD;
    }

    public void reset() {
        currentGain = enabled ? CLOSED : OPEN;
    }

    public NoiseGate enabled(boolean v) {
        this.enabled = v;
        if (!v) {
            currentGain = OPEN;
        }
        return this;
    }

    public NoiseGate attackRate(double v) {
        this.attackRate = Math.max(0.01, Math.min(1.0, v));
        return this;
    }

    public NoiseGate releaseRate(double v) {
        this.releaseRate = Math.max(0.001, Math.min(1.0, v));
        return this;
    }
}
