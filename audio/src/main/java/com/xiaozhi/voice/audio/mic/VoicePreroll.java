package com.xiaozhi.voice.audio.mic;

import com.xiaozhi.voice.audio.AudioFormat;
import java.util.Arrays;
import java.util.function.Consumer;

/** Main recorder worker only: at most 100 ms of unsent PCM, in chronological order. */
final class VoicePreroll {
    private final byte[][] frames = new byte[5][AudioFormat.FRAME_BYTES];
    private int next, size;
    void add(byte[] pcm) {
        System.arraycopy(pcm, 0, frames[next], 0, AudioFormat.FRAME_BYTES);
        next = (next + 1) % frames.length;
        size = Math.min(frames.length, size + 1);
    }
    void drain(Consumer<byte[]> consume) {
        int begin = (next - size + frames.length) % frames.length;
        try { for (int i = 0; i < size; i++) consume.accept(frames[(begin + i) % frames.length]); }
        finally { clear(); }
    }
    void clear() {
        for (byte[] frame : frames) Arrays.fill(frame, (byte) 0);
        size = next = 0;
    }
}
