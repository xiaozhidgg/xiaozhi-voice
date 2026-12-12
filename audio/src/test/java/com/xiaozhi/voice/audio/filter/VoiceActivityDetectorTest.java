package com.xiaozhi.voice.audio.filter;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 语音活动检测测试。 */
class VoiceActivityDetectorTest {

    /** 生成一帧"人声"：中低频正弦，能量较高。 */
    private static byte[] speechFrame() {
        return PcmStatsTest.sine(480, 48000, 220.0, 6000);
    }

    /** 生成一帧安静环境底噪。 */
    private static byte[] quietFrame() {
        return PcmStatsTest.randomNoise(480, 50, 7L);
    }

    /** 生成一帧很大的宽带噪声（风扇/键盘）。 */
    private static byte[] loudNoiseFrame() {
        return PcmStatsTest.randomNoise(480, 4000, 11L);
    }

    // ── 基本判定 ────────────────────────────────────────────

    @Test
    void startsInSilence() {
        VoiceActivityDetector vad = new VoiceActivityDetector();
        assertEquals(VoiceActivityDetector.State.SILENCE, vad.state());
    }

    @Test
    void detectsSpeechAfterStartFrames() {
        VoiceActivityDetector vad = new VoiceActivityDetector().startFrames(2);

        // 第一帧还不够
        vad.process(speechFrame());
        // 第二帧达标
        boolean speaking = vad.process(speechFrame());

        assertTrue(speaking, "连续 2 帧语音后应判定为说话中");
        assertEquals(VoiceActivityDetector.State.SPEAKING, vad.state());
    }

    @Test
    void silenceDoesNotTrigger() {
        VoiceActivityDetector vad = new VoiceActivityDetector();
        for (int i = 0; i < 20; i++) {
            assertFalse(vad.process(quietFrame()), "底噪不该触发语音判定");
        }
    }

    @Test
    void lazyNoiseDoesNotTriggerEvenIfLoud() {
        // 白噪声能量高但过零率接近 0.5，应被判为非人声
        VoiceActivityDetector vad = new VoiceActivityDetector();
        for (int i = 0; i < 20; i++) {
            assertFalse(vad.process(loudNoiseFrame()),
                    "宽带噪声过零率高，不该被当成人声");
        }
    }

    // ── 挂起（hangover）──────────────────────────────────────

    @Test
    void shortPauseDoesNotEndSpeech() {
        VoiceActivityDetector vad = new VoiceActivityDetector()
                .startFrames(1).endFrames(10);

        vad.process(speechFrame());
        assertTrue(vad.state() == VoiceActivityDetector.State.SPEAKING);

        // 短暂停顿（3 帧），还没到挂起阈值
        for (int i = 0; i < 3; i++) {
            assertTrue(vad.process(quietFrame()), "挂起期内仍算说话");
        }
        assertEquals(VoiceActivityDetector.State.SPEAKING, vad.state());
    }

    @Test
    void quietVoicedTailCannotOpenButCanSustainSpeech() {
        for (int threshold : new int[]{0, -40}) {
            var vad = new VoiceActivityDetector().startFrames(1);
            vad.setManualThresholdDb(threshold);
            byte[] quiet = PcmStatsTest.sine(480, 48000, 200, 320);
            assertFalse(vad.process(quiet));
            assertTrue(vad.process(speechFrame()));
            for (int i = 0; i < 50; i++) assertTrue(vad.process(quiet));
            for (int i = 0; i < 15; i++) assertTrue(vad.process(new byte[960]));
            assertFalse(vad.process(new byte[960]));
            assertFalse(vad.process(quiet));
        }
    }

    @Test
    void longPauseEndsSpeech() {
        VoiceActivityDetector vad = new VoiceActivityDetector()
                .startFrames(1).endFrames(5);

        vad.process(speechFrame());
        assertTrue(vad.state() == VoiceActivityDetector.State.SPEAKING);

        // 超过挂起帧数
        for (int i = 0; i < 6; i++) {
            vad.process(quietFrame());
        }
        assertEquals(VoiceActivityDetector.State.SILENCE, vad.state());
    }

    // ── 噪声底自适应 ────────────────────────────────────────

    @Test
    void noiseFloorAdaptsToEnvironment() {
        VoiceActivityDetector vad = new VoiceActivityDetector();
        double initial = vad.noiseFloor();

        // 持续喂明显大于初始底噪（120）的噪声：amplitude=1500 时 RMS 约 866
        byte[] louderNoise = PcmStatsTest.randomNoise(480, 1500, 3L);
        for (int i = 0; i < 200; i++) {
            vad.process(louderNoise);
        }

        assertTrue(vad.noiseFloor() > initial,
                "环境噪声变大后底噪应上升，实际 " + vad.noiseFloor());
    }

    @Test
    void noiseFloorDoesNotCollapseToZero() {
        VoiceActivityDetector vad = new VoiceActivityDetector();
        // 喂大量全静音帧
        for (int i = 0; i < 500; i++) {
            vad.process(new byte[960]);
        }
        // 底噪不能为 0，否则之后任何微小声音都会触发
        assertTrue(vad.noiseFloor() >= 1.0,
                "底噪应保持非零下限，实际 " + vad.noiseFloor());
    }

    @Test
    void absoluteFloorRejectsTinySignals() {
        VoiceActivityDetector vad = new VoiceActivityDetector()
                .absoluteFloor(500).startFrames(1);

        byte[] tiny = PcmStatsTest.sine(480, 48000, 220.0, 100);
        assertFalse(vad.process(tiny), "低于绝对下限的信号不该触发");
    }

    // ── 重置 ────────────────────────────────────────────────

    @Test
    void resetReturnsToInitialState() {
        VoiceActivityDetector vad = new VoiceActivityDetector().startFrames(1);
        vad.process(speechFrame());
        assertEquals(VoiceActivityDetector.State.SPEAKING, vad.state());

        vad.reset();

        assertEquals(VoiceActivityDetector.State.SILENCE, vad.state());
        assertEquals(120.0, vad.noiseFloor(), 0.1);
    }

    // ── 边界 ────────────────────────────────────────────────

    @Test
    void emptyFrameIsSilent() {
        VoiceActivityDetector vad = new VoiceActivityDetector().startFrames(1);
        assertFalse(vad.process(new byte[0]), "空帧不该触发");
    }

    @Test
    void singleSampleFrameDoesNotCrash() {
        VoiceActivityDetector vad = new VoiceActivityDetector();
        vad.process(new byte[2]);  // 1 个采样
        // 不抛异常即通过
    }

    @Test
    void fullScaleSpeechIsDetected() {
        VoiceActivityDetector vad = new VoiceActivityDetector().startFrames(1);
        byte[] loud = PcmStatsTest.sine(480, 48000, 220.0, 20000);
        assertTrue(vad.process(loud), "满幅人声必须能检出");
    }
}
