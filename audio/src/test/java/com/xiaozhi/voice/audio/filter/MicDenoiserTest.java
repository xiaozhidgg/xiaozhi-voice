package com.xiaozhi.voice.audio.filter;

import com.xiaozhi.voice.audio.AudioFormat;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class MicDenoiserTest {
    private static byte[] stereo(IntUnaryOperator signal) {
        byte[] frame = new byte[AudioFormat.FRAME_BYTES];
        for (int i = 0; i < AudioFormat.FRAME_SIZE; i++) {
            short value = (short) signal.applyAsInt(i);
            PcmStats.writeSample(frame, 2 * i, value);
            PcmStats.writeSample(frame, 2 * i + 1, value);
        }
        return frame;
    }

    // 和 Xiph v0.1.1 相同的整块延迟。幅度缩半，概率可控，无需安装动态库。
    private static class DelayedModel implements MicDenoiser.Inference {
        final float[] previous = new float[480];
        int calls, closes;
        float probability = .95f;

        @Override public float process(float[] samples) {
            assertEquals(0, closes);
            assertEquals(480, samples.length);
            calls++;
            for (int i = 0; i < samples.length; i++) {
                float current = samples[i];
                samples[i] = previous[i] * .5f;
                previous[i] = current;
            }
            return probability;
        }

        @Override public void close() { closes++; }
    }

    private static MicFilterChain chain(Supplier<MicDenoiser.Inference> factory) {
        var chain = new MicFilterChain(new VoiceActivityDetector().startFrames(1),
                new AutoGainControl(), new NoiseGate(), factory, () -> null);
        chain.setAiEnabled(true);
        return chain;
    }

    @Test void onlyLoadsAiOnActiveAiFrames() {
        var opens = new AtomicInteger();
        var model = new DelayedModel();
        try (var chain = new MicFilterChain(new VoiceActivityDetector(), new AutoGainControl(),
                new NoiseGate(), () -> { opens.incrementAndGet(); return model; }, () -> null)) {
            chain.process(stereo(i -> 0));
            assertEquals("Java", chain.noiseBackend());
            chain.setAiEnabled(true);
            chain.process(stereo(i -> 0), 0, 0, true);
            assertEquals("Off", chain.noiseBackend());
            assertEquals(0, opens.get());
            chain.process(stereo(i -> 500));
            chain.setAiEnabled(true);
            chain.process(stereo(i -> 500));
            assertEquals(1, opens.get());
            assertEquals("RNNoise", chain.noiseBackend());
            chain.setAiEnabled(false);
            assertEquals(1, model.closes);
            chain.process(stereo(i -> 0));
            assertEquals("Java", chain.noiseBackend());
            assertEquals(1, opens.get());
            assertEquals(4, model.calls);
        }
    }

    @Test void stereoToMonoUsesPcmUnitsAndAlignedDryAcrossStrengthChanges() {
        var model = new DelayedModel();
        // 在去低频前检查混音：常量块用于精确验证各采样，后级高通会滤掉直流。
        var mixer = new MicDenoiser(() -> model, () -> null);
        try {
            byte[] pcm = stereo(i -> i < 480 ? 16000 : -16000);
            for (int i = 0; i < 960; i++) PcmStats.writeSample(pcm, 2*i + 1, (short) (i < 480 ? 8000 : -8000));
            mixer.process(pcm, 100, true, false);
            assertEquals("RNNoise", mixer.backend());
            assertEquals(2, model.calls);
            assertArrayEquals(stereo(i -> i < 480 ? 0 : 6000), pcm);
            pcm = stereo(i -> i < 480 ? 12000 : -12000);
            mixer.process(pcm, 50, true, false);
            assertEquals(4, model.calls);
            // 强度变化在首毫秒过渡，之后必须与上一个块而非当前块混合。
            for (int i = 48; i < 960; i++) assertEquals(i < 480 ? -9000 : 9000, PcmStats.sample(pcm, i * 2));
        } finally {
            mixer.reset();
        }
        assertEquals(1, model.closes);
    }

    @Test void rawNeverLoadsOrDelaysAndReturningToFilteredStartsFresh() {
        var opened = new AtomicInteger();
        var first = new DelayedModel();
        try (var chain = chain(() -> opened.incrementAndGet() == 1 ? first : new DelayedModel())) {
            byte[] raw = PcmStatsTest.randomNoise(1920, 30000, 123);
            byte[] pcm = raw.clone();
            byte[] preGate = new byte[pcm.length];
            assertTrue(chain.process(pcm, 0, 0, false, preGate).shouldSend());
            assertEquals(0, opened.get());
            assertArrayEquals(raw, pcm);
            assertArrayEquals(raw, preGate);
            chain.process(stereo(i -> 12000));
            chain.process(pcm, 0, -10, false);
            assertEquals(1, first.closes);
            assertArrayEquals(raw, pcm);
            assertEquals("Off", chain.noiseBackend());
            chain.process(new byte[pcm.length], 0, 100, true, preGate);
            assertTrue(PcmStats.isSilent(preGate));
            chain.disableAll().reset();
            assertTrue(chain.process(pcm).shouldSend());
            assertArrayEquals(raw, pcm);
            assertEquals(2, opened.get());
        }
    }

    @Test void aiFalseNegativePreservesQuietWordsAndThenClosesOnSilence() {
        var model = new DelayedModel() {
            @Override public float process(float[] samples) {
                java.util.Arrays.fill(samples, 0);
                return 0;
            }
        };
        try (var chain = chain(() -> model)) {
            chain.vad().startFrames(2);
            byte[] preGate = new byte[AudioFormat.FRAME_BYTES];
            for (int frame = 0; frame < 55; frame++) {
                // -40 dBFS 开门，随后连续一秒低约 4 dB 的 200 Hz 弱声。
                int level = frame < 4 ? 1400 : 300;
                byte[] pcm = stereo(i -> (int) (level * Math.sin(i * Math.PI / 120)));
                var result = chain.process(pcm, -40, 100, true, preGate);
                if (frame == 0) {
                    assertFalse(result.shouldSend());
                    assertTrue(PcmStats.rms(preGate) > 200, "首帧应保留可供预录的声音");
                } else {
                    assertTrue(result.isSpeech() && result.shouldSend(), "断音帧 " + frame);
                    assertTrue(PcmStats.rms(pcm) > 80, "门开着但模型已抹掉声音");
                }
            }
            assertTrue(chain.agc().currentGain() <= 2);
            for (int i = 0; i < 50; i++) chain.process(stereo(x -> 0), -40);
            assertFalse(chain.process(stereo(i -> 0), -40).shouldSend());
            chain.reset();
            byte[] below = stereo(i -> (int) (300 * Math.sin(i * Math.PI / 120)));
            assertFalse(chain.process(below, -40, 100, true, preGate).shouldSend());
            for (int i = 0; i < 480; i++) assertEquals(0, PcmStats.sample(preGate, 2*i));
        }
    }

    @Test void softSyllablesCanResumeDuringFadeButCannotOpenAClosedGate() {
        // -40 dBFS 手动开麦，句中停顿 420 ms 后约 -53 dBFS 的音节。
        for (int threshold : new int[]{-40, 0}) for (boolean ai : new boolean[]{false, true}) {
            try (var c = new MicFilterChain(new VoiceActivityDetector(), new AutoGainControl(),
                    new NoiseGate(), DelayedModel::new, DelayedModel::new)) {
                c.setAiEnabled(ai);
                IntUnaryOperator weak = i -> (int) (100 * Math.sin(i * Math.PI / 120));
                IntUnaryOperator loud = i -> (int) (2400 * Math.sin(i * Math.PI / 120));
                for (int i = 0; i < 4; i++) assertFalse(c.process(stereo(weak), threshold).shouldSend());
                c.process(stereo(loud), threshold);
                assertTrue(c.process(stereo(loud), threshold).isSpeech());
                for (int group = 0; group < 3; group++) {
                    for (int i = 0; i < 21; i++) c.process(stereo(j -> 0), threshold);
                    assertTrue(c.process(stereo(weak), threshold).shouldSend());
                    byte[] syllable = stereo(weak);
                    assertTrue(c.process(syllable, threshold).isSpeech());
                    assertTrue(PcmStats.rms(syllable) > 30);
                }
                for (int i = 0; i < 55; i++) c.process(stereo(j -> 0), threshold);
                for (int i = 0; i < 4; i++) assertFalse(c.process(stereo(weak), threshold).shouldSend());
            }
        }
    }

    @Test void steadyLowToneDoesNotLatchManualGateAfterSpeech() {
        try (var c = chain(DelayedModel::new)) {
            assertTrue(c.process(stereo(i -> (int) (2400 * Math.sin(i * Math.PI / 120))), -40).isSpeech());
            for (int i = 0; i < 80; i++) {
                var r = c.process(stereo(j -> (int) (100 * Math.sin(j * Math.PI / 120))), -40);
                if (i >= 55) assertFalse(r.shouldSend());
            }
        }
    }

    @Test void continuousColoredNoiseIsNotMixedBackOrBoostedDuringPtt() {
        // 中等音量、有频带结构且能跨过 VAD 的连续风声。必须测真实发包前电平而非静音门。
        for (boolean ai : new boolean[]{false, true}) {
            var model = new DelayedModel();
            model.probability = ai ? 0 : 1; // Speex 的常量返回值不是人声证据
            try (var c = new MicFilterChain(new VoiceActivityDetector(), new AutoGainControl(),
                    new NoiseGate(), () -> model, () -> model)) {
                c.setAiEnabled(ai);
                var random = new Random(417);
                double[] state = {0};
                double input = 0, output = 0;
                int voiced = 0;
                for (int n = 0; n < 110; n++) {
                    byte[] frame = stereo(i -> (int) (state[0] = .88 * state[0] + random.nextGaussian() * 200));
                    double rms = PcmStats.rms(frame);
                    var r = c.process(frame, -50, 100, false);
                    assertTrue(r.shouldSend());
                    if (r.isSpeech()) voiced++;
                    if (n >= 45) {
                        input += rms * rms;
                        output += Math.pow(PcmStats.rms(frame), 2);
                    }
                }
                assertTrue(voiced > 90);
                assertTrue(output > 0 && output < .03 * input, "noise dB=" + 10 * Math.log10(output / input));
                assertTrue(c.agc().currentGain() < 1.1);
                // 从持续底噪切回声音，第二帧应恢复，不能等一轮慢速衰减。
                for (int i = 0; i < 2; i++) {
                    byte[] voice = stereo(j -> (int) (1600 * Math.sin(j * Math.PI / 120)));
                    c.process(voice, -50, 100, false);
                    if (i == 1) assertTrue(PcmStats.rms(voice) > 650);
                }
            }
        }
    }

    @Test void standardAndAiPttBypassGateButStillFilter() {
        for (boolean ai : new boolean[]{false, true}) {
            try (var chain = new MicFilterChain(new VoiceActivityDetector(), new AutoGainControl(),
                    new NoiseGate(), DelayedModel::new, () -> null)) {
                chain.setAiEnabled(ai);
                byte[] pcm = stereo(i -> (int) (240 * Math.sin(i * Math.PI / 120)));
                byte[] original = pcm.clone();
                var result = chain.process(pcm, -20, 100, false);
                assertTrue(result.shouldSend());
                assertFalse(result.isSpeech());
                assertTrue(PcmStats.rms(pcm) > 40);
                assertFalse(java.util.Arrays.equals(original, pcm));
            }
        }
    }

    @Test void measuredLevelIsRawAndConfidenceChangesNeverMuteOrStopAudio() {
        var model = new DelayedModel();
        try (var chain = chain(() -> model)) {
            byte[] preGate = new byte[AudioFormat.FRAME_BYTES];
            IntUnaryOperator signal = i -> (int) (4096 * Math.sin(i * Math.PI / 120));
            byte[] pcm = stereo(signal);
            assertFalse(chain.process(pcm, -12, 100, true, preGate).isSpeech());
            assertEquals(-21, chain.vad().lastRmsDbfs());
            assertTrue(PcmStats.isSilent(pcm));
            assertTrue(PcmStats.peak(preGate) > 2500);
            for (int i = 0; i < 120; i++) assertTrue(chain.process(stereo(signal), -40).isSpeech());
            double before = chain.agc().currentGain();
            assertTrue(before > 1.8 && before <= 2);
            for (int i = 0; i < 55; i++) {
                model.probability = i % 2 == 0 ? .01f : .99f;
                assertTrue(chain.process(stereo(signal), -40, 100, true, preGate).shouldSend());
                assertTrue(PcmStats.peak(preGate) > 5000);
            }
            chain.process(stereo(i -> 0), -40);
            assertTrue(chain.agc().currentGain() > before * .9);
            for (int i = 0; i < 50; i++) chain.process(stereo(j -> 0), -40);
            assertFalse(chain.process(stereo(i -> 0), -40).shouldSend());
        }
    }

    @Test void aWholeSecondOfSuppressedConsonantsSurvivesBothBackendsAndModes() {
        for (boolean ai : new boolean[]{false, true}) for (boolean auto : new boolean[]{false, true}) {
            var erased = new DelayedModel() {
                @Override public float process(float[] samples) {
                    java.util.Arrays.fill(samples, 0);
                    return 0;
                }
            };
            try (var raw = new MicFilterChain(); var chain = new MicFilterChain(new VoiceActivityDetector(),
                    new AutoGainControl().enabled(false), new NoiseGate(), () -> erased, () -> erased)) {
                chain.setAiEnabled(ai);
                for (int n = 0; n < 80; n++) {
                    // 9 kHz 摩擦音：旧频带判断按过零率否决，超过门挂起和淡出的总长度。
                    double hz = n < 10 || n >= 70 ? 190 : 9000;
                    byte[] pcm = stereo(i -> (int) (1000 * Math.sin(i * 2 * Math.PI * hz / 48000)));
                    var expected = raw.process(pcm.clone(), -42, 0, auto);
                    var actual = chain.process(pcm, -42, 100, auto);
                    assertEquals(expected, actual);
                    if (n > 1) {
                        assertTrue(actual.shouldSend());
                        assertTrue(PcmStats.rms(pcm) > 440, "quiet middle frame " + n);
                    }
                }
            }
        }
    }

    @Test void aiFailureUsesStandardBeforeJavaAndResetClearsDelayedAudio() {
        var delayed = new DelayedModel();
        try (var chain = new MicFilterChain(new VoiceActivityDetector(), new AutoGainControl(), new NoiseGate(),
                () -> { throw new UnsatisfiedLinkError(); }, () -> delayed)) {
            chain.setAiEnabled(true);
            chain.process(stereo(i -> 1000), 0, 100, false);
            assertEquals("SpeexDSP", chain.noiseBackend());
            chain.reset();
            assertEquals(1, delayed.closes);
        }
    }

    @Test void failureInSecondHalfReprocessesWholeFrameAndOnlyRetriesAfterReset() {
        for (int mode = 0; mode < 3; mode++) {
            int fault = mode;
            var model = new DelayedModel() {
                @Override public float process(float[] samples) {
                    float probability = super.process(samples);
                    if (calls == 2) {
                        if (fault == 0) throw new UnsatisfiedLinkError();
                        if (fault == 1) return Float.NaN;
                        samples[0] = Float.POSITIVE_INFINITY;
                    }
                    return probability;
                }
            };
            var opens = new AtomicInteger();
            try (var chain = chain(() -> opens.incrementAndGet() == 1 ? model : new DelayedModel());
                 var fallback = chain(() -> null)) {
                for (int frame = 0; frame < 3; frame++) {
                    byte[] actual = stereo(i -> (int) (5000 * Math.sin(i * .04)));
                    byte[] expected = actual.clone();
                    assertEquals(fallback.process(expected), chain.process(actual));
                    assertArrayEquals(expected, actual);
                    assertEquals("Java", chain.noiseBackend());
                }
                assertEquals(1, opens.get());
                assertEquals(1, model.closes);
                chain.reset();
                assertEquals(-96, chain.vad().lastRmsDbfs());
                chain.process(stereo(i -> 0));
                assertEquals("RNNoise", chain.noiseBackend());
            }
        }
    }

    @Test void closeCannotReleaseDuringInferenceOrReopenAfterwards() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closing = new CountDownLatch(1);
        var model = new DelayedModel() {
            @Override public float process(float[] samples) {
                started.countDown();
                try { assertTrue(release.await(3, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return super.process(samples);
            }
        };
        var executor = Executors.newFixedThreadPool(2);
        var chain = chain(() -> model);
        try {
            var processing = executor.submit(() -> chain.process(stereo(i -> 500)));
            assertTrue(started.await(3, TimeUnit.SECONDS));
            var close = executor.submit(() -> { closing.countDown(); chain.close(); });
            assertTrue(closing.await(3, TimeUnit.SECONDS));
            release.countDown();
            processing.get(3, TimeUnit.SECONDS);
            close.get(3, TimeUnit.SECONDS);
            chain.reset();
            byte[] pcm = stereo(i -> 1234);
            assertFalse(chain.process(pcm).shouldSend());
            assertTrue(PcmStats.isSilent(pcm));
            assertEquals("Closed", chain.noiseBackend());
        } finally {
            release.countDown();
            executor.shutdownNow();
            chain.close();
        }
        assertEquals(2, model.calls);
        assertEquals(1, model.closes);
    }

    /** 只测稳定态采集滤波，排除设备、编解码、网络及一次性模型装载。 */
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "XIAOZHI_VOICE_BENCH", matches = "1")
    void compareFilterCost() {
        var random = new Random(47);
        byte[][] frames = new byte[50][];
        for (int f = 0; f < frames.length; f++) {
            int offset = f * AudioFormat.FRAME_SIZE;
            frames[f] = stereo(i -> (int) (4200 * Math.sin((i + offset) * Math.PI / 120)
                    + 1400 * Math.sin((i + offset) * Math.PI / 400) + random.nextGaussian() * 100));
        }
        for (boolean ai : new boolean[]{false, true}) try (var chain = new MicFilterChain()) {
            chain.setAiEnabled(ai);
            byte[] pcm = new byte[AudioFormat.FRAME_BYTES];
            long[] nanos = new long[5000];
            for (int i = -1000; i < nanos.length; i++) {
                System.arraycopy(frames[Math.floorMod(i, frames.length)], 0, pcm, 0, pcm.length);
                long start = System.nanoTime();
                chain.process(pcm, -50, 100, true);
                if (i >= 0) nanos[i] = System.nanoTime() - start;
            }
            double meanUs = java.util.Arrays.stream(nanos).average().orElseThrow() / 1e3;
            java.util.Arrays.sort(nanos);
            System.out.printf(java.util.Locale.ROOT,
                    "DSP %s n=%d p50=%.2f us p95=%.2f us mean=%.2f us/frame wallBudget=%.3f%%%n",
                    chain.noiseBackend(), nanos.length, nanos[2499] / 1e3, nanos[4749] / 1e3, meanUs,
                    meanUs / (AudioFormat.FRAME_MILLIS * 10.0));
        }
    }

    /** 固定种子的 1.2 秒对照。测门前值，禁用 AGC，避免把停发/增益误算成降噪效果。 */
    @Test void fallbackReducesFanAndKeystrokesWhilePreservingVoicedHarmonics() {
        compareSignals(() -> null, "Java");
    }

    @Test void speexSignalComparisonWhenAvailable() {
        try (var probe = new MicFilterChain()) {
            probe.process(new byte[AudioFormat.FRAME_BYTES]);
            org.junit.jupiter.api.Assumptions.assumeTrue("SpeexDSP".equals(probe.noiseBackend()));
        }
        try (var chain = new MicFilterChain()) {
            chain.process(stereo(i -> 1234), 0, 100, false);
            chain.reset();
            byte[] silent = stereo(i -> 0);
            chain.process(silent, 0, 100, false);
            assertTrue(PcmStats.peak(silent) <= 1);
        }
        compareSignals(SpeexNative::open, "SpeexDSP");
    }

    @Test void realModelSignalComparisonWhenAvailable() {
        try (var probe = new MicFilterChain()) {
            probe.setAiEnabled(true);
            probe.process(new byte[AudioFormat.FRAME_BYTES]);
            org.junit.jupiter.api.Assumptions.assumeTrue("RNNoise".equals(probe.noiseBackend()));
        }
        compareSignals(RnnoiseNative::open, "RNNoise");
    }

    private static void compareSignals(Supplier<MicDenoiser.Inference> factory, String backend) {
        var random = new Random(437);
        IntUnaryOperator fan = i -> (int) (1400 * Math.sin(i * Math.PI / 400) + random.nextGaussian() * 100);
        IntUnaryOperator key = i -> i % 960 < 24 ? random.nextInt(32001) - 16000 : 0;
        IntUnaryOperator voiced = i -> (int) (4200 * Math.sin(i * Math.PI / 120) + 1900 * Math.sin(i * Math.PI / 60));
        double fanDb = measureDb(factory, backend, fan, false);
        double keyDb = measureDb(factory, backend, key, false);
        double voicedDb = measureDb(factory, backend, voiced, true);
        String report = backend + " dB: fan=" + fanDb + ", key=" + keyDb + ", voiced=" + voicedDb;
        assertTrue(fanDb < -10 && keyDb < -12 && voicedDb > -3, report);
        random.setSeed(437);
        checkMixedSignal(factory, backend, i -> fan.applyAsInt(i) + voiced.applyAsInt(i), report);
    }

    private static MicFilterChain signalChain(Supplier<MicDenoiser.Inference> factory, String backend) {
        if (!backend.equals("SpeexDSP")) return chain(factory);
        return new MicFilterChain(new VoiceActivityDetector().startFrames(1), new AutoGainControl(),
                new NoiseGate(), () -> null, factory);
    }

    // 两种信号同时存在时，分别测 60 Hz 风扇和 200 Hz 基频；正交投影消除 10 ms 延迟的影响。
    private static void checkMixedSignal(Supplier<MicDenoiser.Inference> factory, String backend,
                                         IntUnaryOperator signal, String report) {
        try (var chain = signalChain(factory, backend)) {
            chain.agc().enabled(false);
            double fanSin = 0, fanCos = 0, voiceSin = 0, voiceCos = 0;
            byte[] preGate = new byte[AudioFormat.FRAME_BYTES];
            for (int frame = 0; frame < 60; frame++) {
                int offset = frame * AudioFormat.FRAME_SIZE;
                byte[] pcm = stereo(i -> signal.applyAsInt(offset + i));
                var result = chain.process(pcm, -50, 100, true, preGate);
                if (frame < 10) continue;
                assertTrue(result.isSpeech());
                for (int i = 0; i < AudioFormat.FRAME_SIZE; i++) {
                    double phase = (offset + i) * 2 * Math.PI / AudioFormat.SAMPLE_RATE;
                    short x = PcmStats.sample(preGate, i * 2);
                    fanSin += x * Math.sin(60 * phase);
                    fanCos += x * Math.cos(60 * phase);
                    voiceSin += x * Math.sin(200 * phase);
                    voiceCos += x * Math.cos(200 * phase);
                }
            }
            assertEquals(backend, chain.noiseBackend());
            double fanDb = 20 * Math.log10(2 * Math.hypot(fanSin, fanCos) / AudioFormat.SAMPLE_RATE / 1400);
            double voiceDb = 20 * Math.log10(2 * Math.hypot(voiceSin, voiceCos) / AudioFormat.SAMPLE_RATE / 4200);
            String mixed = report + ", mixed 60 Hz=" + fanDb + ", mixed 200 Hz=" + voiceDb;
            System.out.println(mixed);
            assertTrue(fanDb < -3 && voiceDb > -3 && voiceDb - fanDb > 3, mixed);
        }
    }

    private static double measureDb(Supplier<MicDenoiser.Inference> factory, String backend,
                                    IntUnaryOperator signal, boolean speech) {
        try (var chain = signalChain(factory, backend)) {
            chain.agc().enabled(false);
            double in = 0, out = 0;
            byte[] preGate = new byte[AudioFormat.FRAME_BYTES];
            for (int frame = 0; frame < 60; frame++) {
                int offset = frame * AudioFormat.FRAME_SIZE;
                byte[] pcm = stereo(i -> signal.applyAsInt(offset + i));
                double raw = PcmStats.rms(pcm);
                var result = chain.process(pcm, -50, 100, true, preGate);
                if (frame < 10) continue;
                assertEquals(speech, result.isSpeech());
                in += raw * raw;
                out += Math.pow(PcmStats.rms(preGate), 2);
            }
            assertEquals(backend, chain.noiseBackend());
            return 10 * Math.log10(out / in);
        }
    }
}
