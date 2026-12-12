package com.xiaozhi.voice.audio.filter;

/**
 * 语音活动检测（VAD）。
 *
 * <p>判断当前帧是否有人在说话。用途：
 * <ul>
 *   <li>按键说话模式只提供语音指示和增益依据，不参与开关麦</li>
 *   <li>语音激活模式（免按键）下，靠它自动开始/结束发送</li>
 * </ul>
 *
 * <p>算法：自适应噪声底 + 过零率校验 + 双阈值状态机。
 *
 * <p>为什么不只用能量阈值：固定阈值在安静房间能用，但风扇声一大就全程触发。
 * 用自适应噪声底可以跟随环境变化。再用过零率排除"能量高但不是人声"的情况
 * （白噪声过零率接近 0.5，浊音人声远低于此）。
 *
 * <p>为什么用双阈值 + 挂起：单阈值会在字的间隙反复开关，把"你好"切成
 * "你"、"好"两段，听起来一顿一顿。加 hangover（挂起）后，短停顿不算结束。
 */
public class VoiceActivityDetector {

    /** 状态。 */
    public enum State {
        SILENCE,
        SPEAKING
    }

    // ── 可调参数 ────────────────────────────────────────────

    /** 判定为语音所需的最小信噪比（相对噪声底的倍数）。 */
    private double speechThreshold = 3.0;
    /** 过零率上限：超过此值认为是噪声而非人声。 */
    private double maxZeroCrossingRate = 0.45;
    /** 判定开始说话所需的连续语音帧数。 */
    private int startFrames = 2;
    /** 判定结束说话所需的连续静音帧数（挂起时长）。 */
    private int endFrames = 16; // 320 ms，短停顿和弱尾音不立即关门
    /** 噪声底跟踪速度：越小越稳但适应越慢。 */
    private double noiseFloorAdaptRate = 0.02;
    /** 噪声底初始值（约 -46 dBFS，常见室内底噪）。 */
    private double initialNoiseFloor = 120.0;
    /** 绝对能量下限，低于此值一律当静音（防止噪声底被拉到 0 后全员触发）。 */
    private double absoluteFloor = 60.0;
    private volatile double manualFloor = Double.NaN;
    private volatile double lastRms;
    private boolean speechFrame, voiceLike, isolatedClick;
    private double bass;
    private double valley = Double.POSITIVE_INFINITY;

    // ── 状态 ────────────────────────────────────────────────

    private double noiseFloor;
    private State state = State.SILENCE;
    private int consecutiveSpeech;
    private int consecutiveSilence;

    public VoiceActivityDetector() {
        this.noiseFloor = initialNoiseFloor;
    }

    /**
     * 处理一帧。
     *
     * @param pcm 16-bit LE PCM 帧
     * @return 该帧是否属于"正在说话"（含挂起期）
     */
    public boolean process(byte[] pcm) {
        return process(pcm, false);
    }

    /** 淡出期间仍在发送，允许相邻的弱音节恢复话段；门完全关闭后必须重新达标。 */
    boolean process(byte[] pcm, boolean fading) {
        double rms = PcmStats.rms(pcm);
        lastRms = rms;
        // 只从未处理的输入提取特征。立体声的左右样本不是相邻的时间点。
        boolean stereo = pcm.length == com.xiaozhi.voice.audio.AudioFormat.FRAME_BYTES;
        voiceLike = stereo ? stereoVoice(pcm) : PcmStats.zeroCrossingRate(pcm) <= maxZeroCrossingRate;
        // 快速跟随谷底，缓慢上升。只在已开麦时利用音节起伏续接轻声，
        // 不把一个恒定的低电平嗡声当成永远说不完的句子。
        valley = Math.min(rms, valley * 1.08 + 1);
        speechFrame = voiceLike && aboveThreshold(rms, stereo && rms > 1.5 * valley, fading);

        // 噪声底跟踪：静音帧把底噪往下拉（或往上推），语音帧不动
        if (!speechFrame && state == State.SILENCE) {
            noiseFloor = noiseFloor * (1 - noiseFloorAdaptRate)
                    + rms * noiseFloorAdaptRate;
            // 防止底噪被极端安静的环境拉到 0，导致之后全是"语音"
            noiseFloor = Math.max(noiseFloor, 1.0);
        }

        if (speechFrame) {
            consecutiveSpeech++;
            consecutiveSilence = 0;
            if (state == State.SILENCE && consecutiveSpeech >= startFrames) {
                state = State.SPEAKING;
            }
        } else {
            consecutiveSilence++;
            consecutiveSpeech = 0;
            if (state == State.SPEAKING && consecutiveSilence >= endFrames) {
                state = State.SILENCE;
            }
        }

        return state == State.SPEAKING;
    }

    /** 本帧有语音证据，不含挂起期。 */
    boolean hasSpeechEvidence() {
        return speechFrame;
    }

    boolean voiceLike() { return voiceLike; }
    boolean isolatedClick() { return isolatedClick; }

    // 独立排除低频轰鸣、极短的敲击和白噪声。仅用于检测，不从音频中减去低频。
    private boolean stereoVoice(byte[] pcm) {
        double power = 0, highPower = 0, peak = 0;
        int crossings = 0, prev = 0;
        int frames = pcm.length / 4;
        for (int i = 0; i < frames; i++) {
            int x = PcmStats.sample(pcm, 2 * i) + PcmStats.sample(pcm, 2 * i + 1);
            if ((x > 0 && prev < 0) || (x < 0 && prev > 0)) crossings++;
            prev = x;
            bass += .021 * (x - bass); // 约 162 Hz 的单极低通
            double high = x - bass;
            highPower += high * high;
            double p = (double) x * x;
            power += p;
            peak = Math.max(peak, p);
        }
        isolatedClick = peak * frames > 64 * power;
        return power > 0 && highPower >= .16 * power && !isolatedClick
                && crossings <= maxZeroCrossingRate * (frames - 1);
    }

    private boolean aboveThreshold(double rms, boolean rising, boolean fading) {
        double manual = manualFloor;
        boolean adaptive = Double.isNaN(manual);
        double open = adaptive ? Math.max(absoluteFloor, noiseFloor * speechThreshold) : manual;
        if (state == State.SILENCE && !fading) return rms >= open;
        double sustain = adaptive
                ? Math.max(absoluteFloor, noiseFloor * Math.max(1.1, speechThreshold * .5))
                : open * .5;
        // 普通保持阈值约低 6 dB。出现音节起伏时最多放宽至低 20 dB，
        // 不降低首次开麦阈值，也不改变静音后的挂起帧数。
        return rms >= sustain || (rising && rms >= Math.max(24, open * .1));
    }

    /** 0 restores adaptive mode; negative dBFS is a fixed threshold on pre-gain PCM. */
    public void setManualThresholdDb(int db) {
        manualFloor = db == 0 ? Double.NaN : 32768.0 * Math.pow(10, Math.max(-60, Math.min(-12, db)) / 20.0);
    }

    public int lastRmsDbfs() {
        return lastRms <= 0 ? -96 : (int) Math.max(-96, Math.round(20 * Math.log10(lastRms / 32768.0)));
    }

    /** 当前状态。 */
    public State state() {
        return state;
    }

    /** 当前噪声底，调试用。 */
    public double noiseFloor() {
        return noiseFloor;
    }

    /** 重置到初始状态（换设备或重新开始时调用）。 */
    public void reset() {
        state = State.SILENCE;
        consecutiveSpeech = 0;
        consecutiveSilence = 0;
        noiseFloor = initialNoiseFloor;
        lastRms = 0;
        speechFrame = voiceLike = isolatedClick = false;
        bass = 0;
        valley = Double.POSITIVE_INFINITY;
    }

    // ── 配置 ────────────────────────────────────────────────

    public VoiceActivityDetector speechThreshold(double v) {
        this.speechThreshold = Math.max(1.1, v);
        return this;
    }

    public VoiceActivityDetector maxZeroCrossingRate(double v) {
        this.maxZeroCrossingRate = Math.max(0.01, Math.min(1.0, v));
        return this;
    }

    public VoiceActivityDetector startFrames(int v) {
        this.startFrames = Math.max(1, v);
        return this;
    }

    public VoiceActivityDetector endFrames(int v) {
        this.endFrames = Math.max(1, v);
        return this;
    }

    public VoiceActivityDetector noiseFloorAdaptRate(double v) {
        this.noiseFloorAdaptRate = Math.max(0.001, Math.min(0.5, v));
        return this;
    }

    public VoiceActivityDetector absoluteFloor(double v) {
        this.absoluteFloor = Math.max(0, v);
        return this;
    }
}
