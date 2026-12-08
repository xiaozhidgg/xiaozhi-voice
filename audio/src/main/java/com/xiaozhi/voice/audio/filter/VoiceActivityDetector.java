package com.xiaozhi.voice.audio.filter;

/**
 * 语音活动检测（VAD）。
 *
 * <p>判断当前帧是否有人在说话。用途：
 * <ul>
 *   <li>按键说话模式下，没说话的帧不发包——省带宽，也避免把环境噪声传出去</li>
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
    private int endFrames = 10;
    /** 噪声底跟踪速度：越小越稳但适应越慢。 */
    private double noiseFloorAdaptRate = 0.02;
    /** 噪声底初始值（约 -46 dBFS，常见室内底噪）。 */
    private double initialNoiseFloor = 120.0;
    /** 绝对能量下限，低于此值一律当静音（防止噪声底被拉到 0 后全员触发）。 */
    private double absoluteFloor = 60.0;
    private volatile double manualFloor = Double.NaN;
    private double lastRms;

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
        double rms = PcmStats.rms(pcm);
        lastRms = rms;
        double zcr = PcmStats.zeroCrossingRate(pcm);

        boolean frameIsSpeech = isSpeechFrame(rms, zcr);

        // 噪声底跟踪：静音帧把底噪往下拉（或往上推），语音帧不动
        if (!frameIsSpeech) {
            noiseFloor = noiseFloor * (1 - noiseFloorAdaptRate)
                    + rms * noiseFloorAdaptRate;
            // 防止底噪被极端安静的环境拉到 0，导致之后全是"语音"
            noiseFloor = Math.max(noiseFloor, 1.0);
        }

        if (frameIsSpeech) {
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

    private boolean isSpeechFrame(double rms, double zcr) {
        double minimum = manualFloor;
        if (Double.isNaN(minimum)) minimum = Math.max(absoluteFloor, noiseFloor * speechThreshold);
        if (rms < minimum) return false;
        // 过零率过高说明是宽带噪声（风扇、键盘），不是人声
        return zcr <= maxZeroCrossingRate;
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
