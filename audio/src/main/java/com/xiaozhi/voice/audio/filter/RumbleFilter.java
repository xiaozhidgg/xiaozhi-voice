package com.xiaozhi.voice.audio.filter;

import com.xiaozhi.voice.audio.AudioFormat;

/** Native denoisers output dual mono. Remove rumble continuously, without classifying syllables. */
final class RumbleFilter {
    private static final double K = Math.tan(Math.PI * 85 / AudioFormat.SAMPLE_RATE);
    private static final double B0 = 1 / (1 + Math.sqrt(2) * K + K * K);
    private static final double A1 = 2 * (K * K - 1) * B0;
    private static final double A2 = (1 - Math.sqrt(2) * K + K * K) * B0;
    private double z1, z2;

    void process(byte[] pcm, int strength) {
        double mix = strength * .01;
        for (int i = 0; i < AudioFormat.FRAME_SIZE; i++) {
            int x = PcmStats.sample(pcm, 2 * i);
            double high = B0 * x + z1;
            z1 = -2 * B0 * x - A1 * high + z2;
            z2 = B0 * x - A2 * high;
            long y = Math.round(x + mix * (high - x));
            short sample = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, y));
            PcmStats.writeSample(pcm, 2 * i, sample);
            PcmStats.writeSample(pcm, 2 * i + 1, sample);
        }
    }

    void reset() { z1 = z2 = 0; }
}
