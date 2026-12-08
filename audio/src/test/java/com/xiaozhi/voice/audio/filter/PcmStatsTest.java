package com.xiaozhi.voice.audio.filter;

import com.xiaozhi.voice.audio.AudioFormat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PCM 统计量测试。 */
class PcmStatsTest {

    private static final int EPS = 1;

    @Test
    void sampleReadWriteRoundTrip() {
        byte[] pcm = new byte[8];
        PcmStats.writeSample(pcm, 0, (short) 1234);
        PcmStats.writeSample(pcm, 1, (short) -5678);
        PcmStats.writeSample(pcm, 2, Short.MAX_VALUE);
        PcmStats.writeSample(pcm, 3, Short.MIN_VALUE);

        assertEquals(1234, PcmStats.sample(pcm, 0));
        assertEquals(-5678, PcmStats.sample(pcm, 1));
        assertEquals(Short.MAX_VALUE, PcmStats.sample(pcm, 2));
        assertEquals(Short.MIN_VALUE, PcmStats.sample(pcm, 3));
    }

    @Test
    void littleEndianLayout() {
        byte[] pcm = new byte[2];
        PcmStats.writeSample(pcm, 0, (short) 0x1234);
        // 低字节在前
        assertEquals(0x34, pcm[0] & 0xFF);
        assertEquals(0x12, pcm[1] & 0xFF);
    }

    @Test
    void sampleCountIsHalfBytes() {
        assertEquals(4, PcmStats.sampleCount(new byte[8]));
        assertEquals(0, PcmStats.sampleCount(new byte[0]));
    }

    @Test
    void rmsOfSilenceIsZero() {
        assertEquals(0.0, PcmStats.rms(new byte[AudioFormat.FRAME_BYTES]), 0.001);
    }

    @Test
    void rmsOfConstantSignalIsThatValue() {
        byte[] pcm = new byte[100];
        for (int i = 0; i < 50; i++) {
            PcmStats.writeSample(pcm, i, (short) 1000);
        }
        assertEquals(1000.0, PcmStats.rms(pcm), EPS);
    }

    @Test
    void rmsOfFullScaleSquareWaveIsMax() {
        byte[] pcm = new byte[8];
        PcmStats.writeSample(pcm, 0, Short.MAX_VALUE);
        PcmStats.writeSample(pcm, 1, Short.MIN_VALUE);
        PcmStats.writeSample(pcm, 2, Short.MAX_VALUE);
        PcmStats.writeSample(pcm, 3, Short.MIN_VALUE);
        // ±32767 的均方根约等于 32767
        assertEquals(32767.0, PcmStats.rms(pcm), 1.0);
    }

    @Test
    void peakFindsMaxAbs() {
        byte[] pcm = new byte[8];
        PcmStats.writeSample(pcm, 0, (short) 100);
        PcmStats.writeSample(pcm, 1, (short) -5000);
        PcmStats.writeSample(pcm, 2, (short) 3000);
        PcmStats.writeSample(pcm, 3, (short) -200);
        assertEquals(5000, PcmStats.peak(pcm), "应取绝对值最大的");
    }

    @Test
    void zeroCrossingRateOfSilenceIsZero() {
        assertEquals(0.0, PcmStats.zeroCrossingRate(new byte[100]), 0.001);
    }

    @Test
    void zeroCrossingRateOfSlowSineIsLow() {
        // 低频正弦：过零少
        byte[] pcm = sine(100, 48000, 100.0, 8000);
        double zcr = PcmStats.zeroCrossingRate(pcm);
        assertTrue(zcr < 0.02, "低频信号过零率应很低，实际 " + zcr);
    }

    @Test
    void zeroCrossingRateOfHighFrequencyIsHigh() {
        // 接近奈奎斯特频率：几乎每采样都过零
        byte[] pcm = sine(100, 48000, 20000.0, 8000);
        double zcr = PcmStats.zeroCrossingRate(pcm);
        assertTrue(zcr > 0.5, "高频信号过零率应很高，实际 " + zcr);
    }

    @Test
    void zeroCrossingRateOfWhiteNoiseIsAroundHalf() {
        byte[] pcm = randomNoise(1000, 8000, 42L);
        double zcr = PcmStats.zeroCrossingRate(pcm);
        assertTrue(zcr > 0.3 && zcr < 0.7,
                "白噪声过零率应接近 0.5，实际 " + zcr);
    }

    @Test
    void scaleDoublesAmplitude() {
        byte[] pcm = new byte[4];
        PcmStats.writeSample(pcm, 0, (short) 1000);
        PcmStats.writeSample(pcm, 1, (short) -1000);
        PcmStats.scale(pcm, 2.0);
        assertEquals(2000, PcmStats.sample(pcm, 0));
        assertEquals(-2000, PcmStats.sample(pcm, 1));
    }

    @Test
    void scaleClampsOverflow() {
        byte[] pcm = new byte[4];
        PcmStats.writeSample(pcm, 0, (short) 30000);
        PcmStats.scale(pcm, 4.0);
        assertEquals(Short.MAX_VALUE, PcmStats.sample(pcm, 0), "溢出应钳制而非回绕");
    }

    @Test
    void scaleClampsNegativeOverflow() {
        byte[] pcm = new byte[4];
        PcmStats.writeSample(pcm, 0, (short) -30000);
        PcmStats.scale(pcm, 4.0);
        assertEquals(Short.MIN_VALUE, PcmStats.sample(pcm, 0));
    }

    @Test
    void isSilentDetectsAllZero() {
        assertTrue(PcmStats.isSilent(new byte[100]));

        byte[] pcm = new byte[100];
        pcm[57] = 1;
        assertFalse(PcmStats.isSilent(pcm));
    }

    @Test
    void clearZeroesEverything() {
        byte[] pcm = new byte[100];
        java.util.Arrays.fill(pcm, (byte) 0x7F);
        PcmStats.clear(pcm);
        assertTrue(PcmStats.isSilent(pcm));
    }

    // ── 信号生成辅助 ────────────────────────────────────────

    static byte[] sine(int samples, int sampleRate, double freq, int amplitude) {
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            double t = (double) i / sampleRate;
            PcmStats.writeSample(pcm, i,
                    (short) (Math.sin(2 * Math.PI * freq * t) * amplitude));
        }
        return pcm;
    }

    static byte[] randomNoise(int samples, int amplitude, long seed) {
        java.util.Random rnd = new java.util.Random(seed);
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            PcmStats.writeSample(pcm, i,
                    (short) (rnd.nextInt(amplitude * 2 + 1) - amplitude));
        }
        return pcm;
    }
}
