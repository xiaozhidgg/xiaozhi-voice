package com.xiaozhi.voice.audio.filter;

/**
 * 自动增益控制（AGC）。
 *
 * <p>解决的问题：玩家离麦克风远近不同，声音大小差好几倍。
 * 离远了对方听不清，离近了削波失真。AGC 把音量拉到统一水平。
 *
 * <p>策略：追踪语音帧的平滑峰值，向目标峰值靠拢。
 * 增益**降快升慢**——声音突然变大时快速压低（防削波），
 * 变小时缓慢提升（避免把底噪一起放大，产生"呼吸感"）。
 *
 * <p>只在语音帧上生效：静音帧不参与计算，否则安静时的底噪会被
 * 放大到和说话一样响。
 */
public class AutoGainControl {

    /** 麦克风路径：限制底噪放大，失去证据后平滑回到原音量，不逐帧旁路增益。 */
    void processContinuous(byte[] pcm, boolean voiced) {
        if (!enabled) return;
        if (voiced) {
            adjust(pcm, Math.min(2.0, maxGain));
        } else {
            gain += (1.0 - gain) * .08;
            if (Math.abs(gain - 1) < .001) gain = 1;
            if (gain != 1) PcmStats.scale(pcm, gain);
        }
    }

    /** 目标峰值：留 30% 余量给 Opus 编码，避免削波。 */
    private static final double TARGET_PEAK = Short.MAX_VALUE * 0.7;

    /** 增益上限，防止把极弱信号放大成噪声。 */
    private double maxGain = 8.0;
    /** 增益下限，防止把正常信号压得太小。 */
    private double minGain = 0.25;

    /** 压低时的平滑系数（大 = 快）。 */
    private double attackRate = 0.3;
    /** 提升时的平滑系数（小 = 慢）。 */
    private double releaseRate = 0.02;

    /** 低于此峰值不做调整（太安静，调整只会放噪声）。 */
    private static final int MIN_PEAK_TO_ADJUST = 100;

    private double gain = 1.0;
    private double smoothedPeak = 0;

    /** 是否启用。 */
    private boolean enabled = true;

    /**
     * 处理一帧。
     *
     * @param pcm      16-bit LE PCM，原地修改
     * @param isSpeech 该帧是否判定为语音（来自 VAD）
     */
    public void process(byte[] pcm, boolean isSpeech) {
        if (!enabled) {
            return;
        }
        if (!isSpeech) {
            if (gain != 1.0) PcmStats.scale(pcm, gain);
            return;
        }
        adjust(pcm, maxGain);
    }

    private void adjust(byte[] pcm, double limit) {
        int peak = PcmStats.peak(pcm);
        if (peak < MIN_PEAK_TO_ADJUST) {
            if (gain != 1.0) {
                PcmStats.scale(pcm, gain);
            }
            return;
        }

        // 平滑峰值：单帧峰值抖动大，平滑后更稳
        smoothedPeak = smoothedPeak == 0 ? peak : smoothedPeak * 0.85 + peak * 0.15;

        double desired = TARGET_PEAK / smoothedPeak;
        desired = Math.max(minGain, Math.min(limit, desired));

        // 降快升慢
        double rate = desired < gain ? attackRate : releaseRate;
        gain = gain * (1 - rate) + desired * rate;

        PcmStats.scale(pcm, gain);

        // 软限幅：即使增益算大了也不会爆音，只是轻微压缩
        softLimit(pcm);
    }

    /**
     * 软限幅。
     *
     * <p>超过阈值的部分用 tanh 压回来，听感上是"暖"的过载而非刺耳的削波。
     */
    private static void softLimit(byte[] pcm) {
        final int threshold = (int) (Short.MAX_VALUE * 0.9);
        int count = PcmStats.sampleCount(pcm);
        for (int i = 0; i < count; i++) {
            int v = PcmStats.sample(pcm, i);
            int abs = Math.abs(v);
            if (abs <= threshold) {
                continue;
            }
            // 超出部分走 tanh 曲线，值域压在 threshold 到 MAX 之间
            double excess = (double) (abs - threshold) / (Short.MAX_VALUE - threshold);
            double limited = threshold + (Short.MAX_VALUE - threshold) * Math.tanh(excess);
            PcmStats.writeSample(pcm, i, (short) (v < 0 ? -limited : limited));
        }
    }

    /** 当前增益（调试用）。 */
    public double currentGain() {
        return gain;
    }

    public void reset() {
        gain = 1.0;
        smoothedPeak = 0;
    }

    public AutoGainControl enabled(boolean v) {
        this.enabled = v;
        if (!v) {
            reset();
        }
        return this;
    }

    public AutoGainControl maxGain(double v) {
        this.maxGain = Math.max(1.0, v);
        return this;
    }

    public AutoGainControl minGain(double v) {
        this.minGain = Math.max(0.05, Math.min(1.0, v));
        return this;
    }

    public AutoGainControl attackRate(double v) {
        this.attackRate = Math.max(0.01, Math.min(1.0, v));
        return this;
    }

    public AutoGainControl releaseRate(double v) {
        this.releaseRate = Math.max(0.001, Math.min(1.0, v));
        return this;
    }
}
