package com.xiaozhi.voice.audio.filter;

import java.util.Arrays;

/**
 * 10 ms 对齐块上的软保护。连续的周期结构比单帧音量更能区分人声和风噪。
 * 仅控制混音，不参与开麦、关麦或发包。每路独占工作区，不增加帧延迟。
 */
final class BackgroundSuppressor {
    private static final int N = 120; // 48 kHz 每四个采样归并为一点
    private final float[] history = new float[2 * N];
    private float previous;
    private int hold, tail, warmup;
    private double valley = Double.POSITIVE_INFINITY;
    private float speech;

    float analyze(float[] dry, boolean candidate, float modelSpeech) {
        System.arraycopy(history, N, history, 0, N);
        double power = 0, energy = 0;
        for (float x : dry) energy += x * x;
        for (int i = 0; i < N; i++) {
            int j = 4 * i;
            float x = (dry[j] + dry[j + 1] + dry[j + 2] + dry[j + 3]) * .25f;
            float detail = x - .91f * previous;
            previous = x;
            history[N + i] = detail;
            power += detail * detail;
        }
        double periodicity = 0;
        if (candidate && power > N) {
            // 约 100~500 Hz。归一化后，轻声不必和正常说话一样响。
            double past = power;
            for (int lag = 1; lag <= N; lag++) {
                float add = history[N - lag], remove = history[2 * N - lag];
                past += add * add - remove * remove;
                if (lag < 24 || past < .05 * power) continue;
                double cross = 0;
                for (int i = N; i < 2 * N; i++) cross += history[i] * history[i - lag];
                if (cross > 0) periodicity = Math.max(periodicity, cross / Math.sqrt(power * past));
            }
        }
        // 辅音常缺乏周期性。只在持续缺乏人声证据时逐渐收回保护。
        double rms = Math.sqrt(energy / dry.length);
        valley = Math.min(rms, valley * 1.04 + .5);
        boolean changing = rms > 2.1 * valley;
        // 电机、键盘的高频成分也可能有周期，须同时检查低频占比和声强起伏。
        boolean bright = 4 * power > .30 * energy;
        if (bright && periodicity < .94) periodicity *= .5;
        double evidence = candidate ? Math.max(periodicity, modelSpeech * .88) : 0;
        if (tail > 0) tail--;
        if (evidence >= .83 || (changing && evidence >= .61)) {
            hold = 20;
            tail = 65;
            speech = 1;
        } else if (hold > 0) {
            hold--;
        } else {
            float partial = (float) Math.max(0, (evidence - .52) * 2.5);
            speech = Math.max(speech * .85f, partial);
        }
        // 启动最初两帧不作额外衰减。
        if (warmup < 4) { warmup++; return 1; }
        // 句内的轻声未必有基频。只保留最近 650 ms 的弱音保护，不让它自我续期。
        if (tail > 0 && candidate) {
            float quiet = (float) Math.max(0, Math.min(1, (230 - rms) / 80));
            return Math.max(speech, .78f * quiet);
        }
        return speech;
    }

    void reset() {
        Arrays.fill(history, 0);
        previous = speech = 0;
        hold = tail = warmup = 0;
        valley = Double.POSITIVE_INFINITY;
    }
}
