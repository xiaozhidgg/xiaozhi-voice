package com.xiaozhi.voice.audio.util;

import com.xiaozhi.voice.audio.AudioFormat;

import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Line;
import javax.sound.sampled.Mixer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 音频工具。
 *
 * <p>改编自 MC-U-Team/Voice-Chat 的 {@code AudioUtil}（Apache-2.0）。
 */
public final class AudioUtil {

    private AudioUtil() {
    }

    /** 构造 {@code javax.sound} 的音频格式对象。 */
    public static javax.sound.sampled.AudioFormat javasoundFormat() {
        return new javax.sound.sampled.AudioFormat(
                AudioFormat.SAMPLE_RATE,
                AudioFormat.BITS_PER_SAMPLE,
                AudioFormat.CHANNELS,
                true,   // signed
                false   // little-endian
        );
    }

    /**
     * 按名称查找音频设备。
     *
     * <p>找不到同名设备时返回第一个支持该线路类型的设备（即系统默认），
     * 这与原实现行为一致——玩家切换设备后即使设备名变了也不会静音。
     *
     * @param name     设备名，null 表示直接用默认
     * @param lineInfo 线路类型
     * @return 匹配的 Mixer，无可用设备时返回 null
     */
    public static Mixer findMixer(String name, Line.Info lineInfo) {
        Mixer fallback = null;
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            Mixer mixer = AudioSystem.getMixer(info);
            if (!mixer.isLineSupported(lineInfo)) {
                continue;
            }
            if (name != null && info.getName().equals(name)) {
                return mixer;
            }
            if (fallback == null) {
                fallback = mixer;
            }
        }
        return fallback;
    }

    /** 列出支持指定线路类型的所有设备名。 */
    public static List<String> findAudioDevices(Line.Info lineInfo) {
        List<String> names = new ArrayList<>();
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            Mixer mixer = AudioSystem.getMixer(info);
            if (mixer.isLineSupported(lineInfo)) {
                names.add(info.getName());
            }
        }
        return names;
    }

    /** 该 Mixer 上是否还有打开的线路。 */
    public static boolean hasLinesOpen(Mixer mixer) {
        return mixer.getSourceLines().length != 0 || mixer.getTargetLines().length != 0;
    }

    /**
     * 计算音量倍率（万分之一单位）。
     *
     * <p>用 tan 曲线而非线性，听感更接近人耳对响度的感知。
     * {@code volume=100} 时约等于 10000（1.0 倍）。
     */
    public static int calculateVolumeMultiplier(int volume) {
        return (int) ((float) Math.tan(volume * 0.0079F) * 10000);
    }

    /** 按倍率就地调整 PCM 音量，带溢出钳制。 */
    public static void changeVolume(byte[] pcm, int multiplier) {
        if (pcm == null || multiplier == 10000) {
            return;
        }
        ShortBuffer buffer = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        for (int i = buffer.position(); i < buffer.limit(); i++) {
            int scaled = buffer.get(i) * multiplier / 10000;
            buffer.put(i, (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, scaled)));
        }
    }

    public record PcmLevel(int rmsPercent, int peakPercent) {
        public static final PcmLevel SILENT = new PcmLevel(0, 0);
    }

    /** Measure per-sample magnitude after applying and saturating a linear gain. */
    public static PcmLevel measurePcm(byte[] pcm, float gain) {
        if (pcm == null || pcm.length < 2 || gain <= 0) return PcmLevel.SILENT;
        int peak = 0, count = pcm.length / 2;
        long squares = 0;
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int sample = scaleSample((short) ((pcm[i] & 255) | (pcm[i + 1] << 8)), gain);
            peak = Math.max(peak, Math.abs(sample));
            squares += (long) sample * sample;
        }
        return new PcmLevel((int) Math.round(Math.sqrt((double) squares / count) * 100 / 32768),
                (int) Math.round(peak * 100.0 / 32768));
    }

    public static short scaleSample(short sample, float gain) {
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(sample * gain)));
    }

    /** 按百分制音量调整 PCM。 */
    public static void changeVolume(byte[] pcm, int volume, int multiplier) {
        if (volume == 100) {
            return;
        }
        changeVolume(pcm, multiplier);
    }
}
