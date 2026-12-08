package com.xiaozhi.voice.audio.filter;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AGC 与噪声门测试。 */
class GainControlTest {

    // ── AGC ────────────────────────────────────────────────

    @Test
    void quietSpeechGetsAmplified() {
        AutoGainControl agc = new AutoGainControl();
        // 很轻的语音，峰值约 4000（目标的 1/5）
        byte[] pcm = PcmStatsTest.sine(480, 48000, 220.0, 4000);
        int before = PcmStats.peak(pcm);

        // 跑若干帧让增益收敛
        for (int i = 0; i < 100; i++) {
            byte[] frame = PcmStatsTest.sine(480, 48000, 220.0, 4000);
            agc.process(frame, true);
            if (i == 99) {
                pcm = frame;
            }
        }

        int after = PcmStats.peak(pcm);
        assertTrue(after > before,
                "轻语音应被放大，之前 " + before + " 之后 " + after);
        assertTrue(agc.currentGain() > 1.0, "增益应大于 1");
    }

    @Test
    void loudSpeechGetsAttenuated() {
        AutoGainControl agc = new AutoGainControl();

        byte[] last = null;
        for (int i = 0; i < 100; i++) {
            byte[] frame = PcmStatsTest.sine(480, 48000, 220.0, 32000);
            agc.process(frame, true);
            last = frame;
        }

        assertTrue(agc.currentGain() < 1.0, "满幅信号应被压低");
        assertTrue(PcmStats.peak(last) <= Short.MAX_VALUE, "不能削波");
    }

    @Test
    void silenceIsNotAmplified() {
        AutoGainControl agc = new AutoGainControl();
        byte[] silence = new byte[960];

        for (int i = 0; i < 100; i++) {
            agc.process(silence, false);
        }

        assertEquals(1.0, agc.currentGain(), 0.001,
                "静音帧不该推动增益变化");
        assertTrue(PcmStats.isSilent(silence));
    }

    @Test
    void gainRespectsMaxLimit() {
        AutoGainControl agc = new AutoGainControl().maxGain(4.0);
        // 极弱信号
        for (int i = 0; i < 200; i++) {
            agc.process(PcmStatsTest.sine(480, 48000, 220.0, 150), true);
        }
        assertTrue(agc.currentGain() <= 4.01,
                "增益应受上限约束，实际 " + agc.currentGain());
    }

    @Test
    void tooQuietFrameIsIgnored() {
        AutoGainControl agc = new AutoGainControl();
        // 峰值低于 MIN_PEAK_TO_ADJUST(100)
        byte[] tiny = PcmStatsTest.sine(480, 48000, 220.0, 50);
        agc.process(tiny, true);
        assertEquals(1.0, agc.currentGain(), 0.001);
    }

    @Test
    void softLimitPreventsClipping() {
        AutoGainControl agc = new AutoGainControl().maxGain(8.0).attackRate(0.9).releaseRate(0.9);
        byte[] pcm = PcmStatsTest.sine(480, 48000, 220.0, 30000);
        for (int i = 0; i < 50; i++) {
            agc.process(pcm, true);
        }
        // 所有采样都必须在 short 范围内（没有回绕）
        for (int i = 0; i < PcmStats.sampleCount(pcm); i++) {
            int v = PcmStats.sample(pcm, i);
            assertTrue(v >= Short.MIN_VALUE && v <= Short.MAX_VALUE);
        }
    }

    @Test
    void disabledAgcIsNoOp() {
        AutoGainControl agc = new AutoGainControl().enabled(false);
        byte[] pcm = PcmStatsTest.sine(480, 48000, 220.0, 500);
        int before = PcmStats.peak(pcm);

        agc.process(pcm, true);

        assertEquals(before, PcmStats.peak(pcm), "禁用后不该改动音频");
        assertEquals(1.0, agc.currentGain(), 0.001);
    }

    @Test
    void resetRestoresUnityGain() {
        AutoGainControl agc = new AutoGainControl();
        for (int i = 0; i < 50; i++) {
            agc.process(PcmStatsTest.sine(480, 48000, 220.0, 500), true);
        }
        assertFalse(Math.abs(agc.currentGain() - 1.0) < 0.001);

        agc.reset();
        assertEquals(1.0, agc.currentGain(), 0.001);
    }

    // ── 噪声门 ──────────────────────────────────────────────

    @Test
    void gateStartsClosed() {
        NoiseGate gate = new NoiseGate();
        assertTrue(gate.isFullyClosed(), "初始应为关闭");
    }

    @Test
    void gateOpensOnSpeech() {
        NoiseGate gate = new NoiseGate();

        // 每帧新建：若反复处理同一数组，会被累积衰减，无法验证单帧效果
        for (int i = 0; i < 10; i++) {
            gate.process(PcmStatsTest.sine(480, 48000, 220.0, 5000), true);
        }

        assertFalse(gate.isFullyClosed(), "说话时应打开");
        assertEquals(1.0, gate.currentGain(), 0.01);

        // 完全打开后，新的语音帧应原样通过
        byte[] fresh = PcmStatsTest.sine(480, 48000, 220.0, 5000);
        gate.process(fresh, true);
        assertTrue(PcmStats.peak(fresh) > 4900, "开启时不该衰减，实际 " + PcmStats.peak(fresh));
    }

    @Test
    void gateClosesOnSilence() {
        NoiseGate gate = new NoiseGate();

        // 先打开
        for (int i = 0; i < 10; i++) {
            gate.process(PcmStatsTest.sine(480, 48000, 220.0, 5000), true);
        }

        // 再静音若干帧（releaseRate=0.25 时约 24 帧到静音，用 40 帧保险）
        byte[] last = null;
        for (int i = 0; i < 40; i++) {
            last = PcmStatsTest.sine(480, 48000, 220.0, 5000);
            gate.process(last, false);
        }

        assertTrue(gate.isFullyClosed(), "持续静音后应关闭");
        assertTrue(PcmStats.isSilent(last), "关闭后应完全静音");
    }

    @Test
    void gateFadesOutGradually() {
        NoiseGate gate = new NoiseGate();

        for (int i = 0; i < 10; i++) {
            gate.process(PcmStatsTest.sine(480, 48000, 220.0, 5000), true);
        }
        double openGain = gate.currentGain();

        // 一帧静音后不应该直接归零（否则会咔哒）
        byte[] pcm = PcmStatsTest.sine(480, 48000, 220.0, 5000);
        gate.process(pcm, false);

        assertTrue(gate.currentGain() < openGain, "增益应开始下降");
        assertFalse(gate.isFullyClosed(), "一帧不该完全关闭，需要淡出");
        assertFalse(PcmStats.isSilent(pcm), "还有残留信号，说明是平滑淡出");
    }

    @Test
    void gateOpensFasterThanItCloses() {
        NoiseGate gate = new NoiseGate();

        // 打开：应很快
        for (int i = 0; i < 3; i++) {
            gate.process(PcmStatsTest.sine(480, 48000, 220.0, 5000), true);
        }
        double afterOpen = gate.currentGain();

        // 关闭：3 帧后仍未完全关闭
        for (int i = 0; i < 3; i++) {
            gate.process(PcmStatsTest.sine(480, 48000, 220.0, 5000), false);
        }
        double afterClose = gate.currentGain();

        assertTrue(afterOpen > 0.8, "3 帧内应基本打开，实际 " + afterOpen);
        assertTrue(afterClose > 0.3, "3 帧内不该关闭太快，实际 " + afterClose);
    }

    @Test
    void disabledGateLeavesAudioUntouched() {
        NoiseGate gate = new NoiseGate().enabled(false);
        byte[] pcm = PcmStatsTest.sine(480, 48000, 220.0, 3000);
        int before = PcmStats.peak(pcm);

        gate.process(pcm, false);

        assertEquals(before, PcmStats.peak(pcm), "禁用后静音帧也不该被清空");
    }

    // ── 处理链 ──────────────────────────────────────────────

    @Test
    void chainReportsSpeechCorrectly() {
        MicFilterChain chain = new MicFilterChain();
        chain.vad().startFrames(1);

        MicFilterChain.Result speech = chain.process(
                PcmStatsTest.sine(480, 48000, 220.0, 8000));
        assertTrue(speech.isSpeech(), "高能量低频信号应判为语音");
        assertTrue(speech.shouldSend(), "语音帧应发送");

        // 连续静音（噪声门淡出约需 24 帧，用 60 帧保险）
        MicFilterChain.Result silence = null;
        for (int i = 0; i < 60; i++) {
            silence = chain.process(new byte[960]);
        }
        assertFalse(silence.isSpeech());
        assertFalse(silence.shouldSend(), "噪声门关闭后不该发送");
    }

    @Test
    void chainResetClearsAll() {
        MicFilterChain chain = new MicFilterChain();
        chain.vad().startFrames(1);

        chain.process(PcmStatsTest.sine(480, 48000, 220.0, 8000));
        assertFalse(chain.gate().isFullyClosed());

        chain.reset();

        assertTrue(chain.gate().isFullyClosed(), "重置后门应关闭");
        assertEquals(1.0, chain.agc().currentGain(), 0.001);
    }

    @Test
    void chainDisableAllLeavesAudioUnchanged() {
        MicFilterChain chain = new MicFilterChain().disableAll();
        byte[] pcm = PcmStatsTest.sine(480, 48000, 220.0, 3000);
        byte[] copy = pcm.clone();

        chain.process(pcm);

        // VAD 仍会跑，但 AGC 和门都被禁用 → 内容不变
        assertTrue(java.util.Arrays.equals(copy, pcm),
                "禁用全部处理时音频应逐字节不变");
    }
}
