package com.xiaozhi.voice.audio.filter;

/**
 * 16-bit 小端 PCM 的统计量。
 *
 * <p>所有音频处理组件（VAD、噪声门、AGC）都需要这些量，
 * 集中在这里避免重复实现——尤其是过零率这种容易写错的下标计算。
 */
public final class PcmStats {

    private PcmStats() {
    }

    /** 从 PCM 字节读第 index 个采样（16-bit LE）。 */
    public static short sample(byte[] pcm, int index) {
        int lo = pcm[index * 2] & 0xFF;
        int hi = pcm[index * 2 + 1];
        return (short) ((hi << 8) | lo);
    }

    /** 写入第 index 个采样。 */
    public static void writeSample(byte[] pcm, int index, short value) {
        pcm[index * 2] = (byte) (value & 0xFF);
        pcm[index * 2 + 1] = (byte) ((value >> 8) & 0xFF);
    }

    /** 采样数（字节数 / 2）。 */
    public static int sampleCount(byte[] pcm) {
        return pcm.length / 2;
    }

    /**
     * 均方根，衡量整体响度。
     *
     * <p>比峰值更能反映人耳感知的响度，也比平均绝对值对突发噪声更敏感。
     */
    public static double rms(byte[] pcm) {
        int count = sampleCount(pcm);
        if (count == 0) {
            return 0;
        }
        long sum = 0;
        for (int i = 0; i < count; i++) {
            int v = sample(pcm, i);
            sum += (long) v * v;
        }
        return Math.sqrt((double) sum / count);
    }

    /** 峰值绝对值。 */
    public static int peak(byte[] pcm) {
        int count = sampleCount(pcm);
        int max = 0;
        for (int i = 0; i < count; i++) {
            int v = Math.abs(sample(pcm, i));
            if (v > max) {
                max = v;
            }
        }
        return max;
    }

    /**
     * 过零率（0.0 ~ 1.0）。
     *
     * <p>区分语音与噪声的关键特征：
     * 浊音（元音）能量高但过零率低；清音（辅音）过零率高；
     * 白噪声过零率接近 0.5。
     */
    public static double zeroCrossingRate(byte[] pcm) {
        int count = sampleCount(pcm);
        if (count < 2) {
            return 0;
        }
        int crossings = 0;
        short prev = sample(pcm, 0);
        for (int i = 1; i < count; i++) {
            short cur = sample(pcm, i);
            // 符号不同即为过零（忽略等于 0 的情况，避免抖动）
            if ((prev > 0 && cur < 0) || (prev < 0 && cur > 0)) {
                crossings++;
            }
            prev = cur;
        }
        return (double) crossings / (count - 1);
    }

    /** 是否整帧静音（全零）。 */
    public static boolean isSilent(byte[] pcm) {
        for (byte b : pcm) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    /** 整帧乘一个系数，带溢出钳制。 */
    public static void scale(byte[] pcm, double factor) {
        int count = sampleCount(pcm);
        for (int i = 0; i < count; i++) {
            int v = (int) Math.round(sample(pcm, i) * factor);
            writeSample(pcm, i, (short) Math.max(Short.MIN_VALUE,
                    Math.min(Short.MAX_VALUE, v)));
        }
    }

    /** 整帧清零。 */
    public static void clear(byte[] pcm) {
        java.util.Arrays.fill(pcm, (byte) 0);
    }
}
