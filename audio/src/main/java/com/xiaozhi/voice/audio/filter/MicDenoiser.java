package com.xiaozhi.voice.audio.filter;

import com.xiaozhi.voice.audio.AudioFormat;

import java.util.Arrays;
import java.util.function.Supplier;

/** 降噪只改变声音，不决定开关麦。单路独享历史，失败时从原始 PCM 重做整帧。 */
final class MicDenoiser {
    private static final int BLOCK = AudioFormat.SAMPLE_RATE / 100;

    interface Inference extends AutoCloseable {
        float process(float[] samples);
        @Override void close();
    }

    private final Supplier<Inference> ai, standard;
    private Inference engine;
    private String backend = "Java";
    private boolean tried;
    private final float[] output = new float[AudioFormat.FRAME_SIZE];
    private final float[] wet = new float[BLOCK];
    private final float[] delayed = new float[BLOCK];
    private boolean delayedSpeech;
    private final BackgroundSuppressor background = new BackgroundSuppressor();
    private float dryMix, postGain = 1, protection;
    private double hp1, hp2, lowPass;

    MicDenoiser(Supplier<Inference> ai, Supplier<Inference> standard) {
        this.ai = ai;
        this.standard = standard;
    }

    String backend() { return backend; }
    boolean allowBoost() { return engine == null || protection > .6f; }

    private void open(Supplier<Inference> factory, String name) {
        try {
            engine = factory.get();
            if (engine != null) backend = name;
        } catch (RuntimeException | LinkageError unavailable) {
            // 缺库或架构不匹配时只在下一次录音会话重试。
        }
    }

    void process(byte[] pcm, int strength, boolean useAi, boolean protect) {
        if (!tried) {
            tried = true;
            if (useAi) open(ai, "RNNoise");
            if (engine == null) open(standard, "SpeexDSP");
        }
        float mix = strength / 100f;
        while (engine != null) {
            try {
                nativeFrame(pcm, mix, protect);
                writeStereo(pcm);
                return;
            } catch (RuntimeException | LinkageError failed) {
                boolean retryStandard = backend.equals("RNNoise");
                release();
                if (retryStandard) open(standard, "SpeexDSP");
            }
        }
        javaFrame(pcm, mix);
        writeStereo(pcm);
    }

    private static float mono(byte[] pcm, int i) {
        return (PcmStats.sample(pcm, 2 * i) + PcmStats.sample(pcm, 2 * i + 1)) * .5f;
    }

    private void nativeFrame(byte[] pcm, float strength, boolean protect) {
        for (int base = 0; base < output.length; base += BLOCK) {
            for (int i = 0; i < BLOCK; i++) wet[i] = mono(pcm, base + i);
            float confidence = engine.process(wet);
            if (!Float.isFinite(confidence) || confidence < 0 || confidence > 1) {
                throw new IllegalStateException("Invalid DSP result");
            }
            // 两个原生后端均延迟 480 点。只与上一块等时原声比较，避免相消和重影。
            // 以输出在原音上的投影衡量保留量，不以模型概率作为开关。
            double energy = 0, projection = 0;
            for (int i = 0; i < BLOCK; i++) {
                if (!Float.isFinite(wet[i])) throw new IllegalStateException("Invalid denoised sample");
                energy += delayed[i] * delayed[i];
                projection += delayed[i] * wet[i];
            }
            double ratio = energy > 0 ? projection / energy : 1;
            // SpeexDSP 的返回值不是概率。RNNoise 仅可增加保护，不可否决人声。
            protection = background.analyze(delayed, delayedSpeech,
                    backend.equals("RNNoise") ? confidence : 0);
            double floor = delayedSpeech ? .035 + .685 * protection : .035;
            // 最少混回多少干声才能满足保留量：d + (1-d)*ratio >= floor。
            float reserve = ratio < floor ? (float) ((floor - ratio) / (1 - ratio)) : 0;
            float target = Math.max(1 - strength, reserve);
            // 1 ms 恢复、10 ms 释放。起音前的空块不参与交叉淡化。
            int ramp = target > dryMix ? 48 : BLOCK;
            float slope = (target - dryMix) / ramp;
            // 闲时再压低已滤波信号；滑杆未满时保留相应比例的原声。
            float gain = 1 - strength * .82f * (1 - protection);
            int gainRamp = gain > postGain ? 48 : BLOCK;
            float gainSlope = (gain - postGain) / gainRamp;
            for (int i = 0; i < BLOCK; i++) {
                float dry = i < ramp ? dryMix + slope * (i + 1) : target;
                float scale = i < gainRamp ? postGain + gainSlope * (i + 1) : gain;
                output[base + i] = (delayed[i] * dry + wet[i] * (1 - dry)) * scale;
                delayed[i] = mono(pcm, base + i);
            }
            postGain = gain;
            dryMix = target;
            delayedSpeech = protect;
        }
    }

    // 无原生库时只保留连续的二阶高通和低通，不按 10 ms 块给辅音或爆破音打折。
    private static final double K = Math.tan(Math.PI * 110 / AudioFormat.SAMPLE_RATE);
    private static final double B0 = 1 / (1 + Math.sqrt(2) * K + K * K);
    private static final double A1 = 2 * (K * K - 1) * B0;
    private static final double A2 = (1 - Math.sqrt(2) * K + K * K) * B0;

    private void javaFrame(byte[] pcm, float mix) {
        for (int i = 0; i < output.length; i++) {
            float x = mono(pcm, i);
            double high = B0 * x + hp1;
            hp1 = -2 * B0 * x - A1 * high + hp2;
            hp2 = B0 * x - A2 * high;
            lowPass += .55 * (high - lowPass);
            output[i] = x + mix * ((float) lowPass - x);
        }
    }

    private void writeStereo(byte[] pcm) {
        for (int i = 0; i < output.length; i++) {
            short value = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(output[i])));
            PcmStats.writeSample(pcm, i * 2, value);
            PcmStats.writeSample(pcm, i * 2 + 1, value);
        }
    }

    private void release() {
        Inference old = engine;
        engine = null;
        backend = "Java";
        delayedSpeech = false;
        background.reset();
        postGain = 1;
        protection = dryMix = 0;
        hp1 = hp2 = lowPass = 0;
        Arrays.fill(delayed, 0);
        if (old != null) {
            try {
                old.close();
            } catch (RuntimeException | LinkageError ignored) {
                // 已解除引用；损坏的可选库不应使录音线程退出。
            }
        }
    }

    void reset() {
        release();
        tried = false;
        Arrays.fill(wet, 0);
        Arrays.fill(output, 0);
    }
}
