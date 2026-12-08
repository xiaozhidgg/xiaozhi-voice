package com.xiaozhi.voice.audio.spatial;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 衰减模型数值测试：纯计算，不依赖音频设备。 */
class AttenuationTest {

    private static final float EPS = 1e-4F;

    // ── 线性衰减 ────────────────────────────────────────────

    @Test
    void linearIsFullVolumeAtZeroDistance() {
        assertEquals(1.0F, Attenuation.LINEAR.gain(0F, 48F), EPS);
    }

    @Test
    void linearIsSilentAtMaxRange() {
        assertEquals(0.0F, Attenuation.LINEAR.gain(48F, 48F), EPS);
    }

    @Test
    void linearIsSilentBeyondMaxRange() {
        assertEquals(0.0F, Attenuation.LINEAR.gain(100F, 48F), EPS);
    }

    @Test
    void linearIsHalfAtHalfRange() {
        assertEquals(0.5F, Attenuation.LINEAR.gain(24F, 48F), EPS);
    }

    @Test
    void linearIsMonotonicallyDecreasing() {
        float prev = 1.0F;
        for (int d = 0; d <= 48; d++) {
            float g = Attenuation.LINEAR.gain(d, 48F);
            assertTrue(g <= prev + EPS, "距离 " + d + " 时音量不应上升");
            prev = g;
        }
    }

    // ── 反比衰减 ────────────────────────────────────────────

    @Test
    void inverseIsQuieterThanLinearAtMidRange() {
        // 反比模型在中间距离应比线性更轻，这是它的设计目的
        float linear = Attenuation.LINEAR.gain(24F, 48F);
        float inverse = Attenuation.INVERSE.gain(24F, 48F);
        assertTrue(inverse < linear,
                "反比模型在中距离应更轻，实际 inverse=" + inverse + " linear=" + linear);
    }

    @Test
    void inverseIsSilentAtMaxRange() {
        assertEquals(0.0F, Attenuation.INVERSE.gain(48F, 48F), EPS);
    }

    @Test
    void inverseIsMonotonicallyDecreasing() {
        float prev = 1.0F;
        for (int d = 0; d <= 48; d++) {
            float g = Attenuation.INVERSE.gain(d, 48F);
            assertTrue(g <= prev + EPS, "距离 " + d + " 时音量不应上升");
            prev = g;
        }
    }

    // ── 不衰减 ─────────────────────────────────────────────

    @Test
    void noneIsAlwaysFullVolume() {
        assertEquals(1.0F, Attenuation.NONE.gain(0F, 48F), EPS);
        assertEquals(1.0F, Attenuation.NONE.gain(500F, 48F), EPS);
    }

    // ── 边界与命名 ──────────────────────────────────────────

    @Test
    void zeroMaxRangeIsSilent() {
        assertEquals(0.0F, Attenuation.LINEAR.gain(0F, 0F), EPS);
        assertEquals(0.0F, Attenuation.INVERSE.gain(0F, 0F), EPS);
    }

    @Test
    void negativeDistanceIsTreatedAsZero() {
        assertEquals(1.0F, Attenuation.LINEAR.gain(-10F, 48F), EPS);
    }

    @Test
    void byNameResolvesKnownModels() {
        assertEquals(Attenuation.INVERSE, Attenuation.byName("inverse"));
        assertEquals(Attenuation.NONE, Attenuation.byName("NONE"));
        assertEquals(Attenuation.LINEAR, Attenuation.byName("linear"));
    }

    @Test
    void thresholdKeepsFullVolumeInsideRange() {
        // 阈值型：范围内任何距离都是全音量，没有渐变
        assertEquals(1.0F, Attenuation.THRESHOLD.gain(0F, 48F), 0.001F);
        assertEquals(1.0F, Attenuation.THRESHOLD.gain(24F, 48F), 0.001F);
        assertEquals(1.0F, Attenuation.THRESHOLD.gain(47.9F, 48F), 0.001F);
    }

    @Test
    void thresholdSilencesAtBoundary() {
        assertEquals(0.0F, Attenuation.THRESHOLD.gain(48F, 48F), 0.001F);
        assertEquals(0.0F, Attenuation.THRESHOLD.gain(100F, 48F), 0.001F);
    }

    @Test
    void thresholdDiffersFromLinearInMidRange() {
        // 同样在 24 格：线性只剩一半，阈值仍是满音量
        assertEquals(0.5F, Attenuation.LINEAR.gain(24F, 48F), 0.001F);
        assertEquals(1.0F, Attenuation.THRESHOLD.gain(24F, 48F), 0.001F);
    }

    @Test
    void thresholdHandlesZeroRange() {
        assertEquals(0.0F, Attenuation.THRESHOLD.gain(0F, 0F), 0.001F);
    }

    @Test
    void byNameResolvesThreshold() {
        assertEquals(Attenuation.THRESHOLD, Attenuation.byName("threshold"));
        assertEquals(Attenuation.THRESHOLD, Attenuation.byName("THRESHOLD"));
    }

    @Test
    void byNameFallsBackToLinear() {
        assertEquals(Attenuation.LINEAR, Attenuation.byName(null));
        assertEquals(Attenuation.LINEAR, Attenuation.byName("unknown"));
    }
}
