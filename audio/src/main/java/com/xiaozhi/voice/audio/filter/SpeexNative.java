package com.xiaozhi.voice.audio.filter;

import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.SharedLibrary;

import java.lang.ref.Cleaner;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

import static com.xiaozhi.voice.audio.filter.DspLibrary.symbol;

/** One preprocessor per microphone. The C wrapper fixes the sample rate, block size and options. */
final class SpeexNative implements MicDenoiser.Inference {
    private static final int FRAME = 480;
    private static final Cleaner CLEANER = Cleaner.create();
    private record Binding(SharedLibrary library, long create, long process, long destroy) { }
    private static final Binding BINDING = Boolean.getBoolean("xiaozhi.voice.disableSpeex") ? null :
            DspLibrary.load("speexdsp", lib -> new Binding(lib, symbol(lib, "xz_create"),
                    symbol(lib, "xz_process"), symbol(lib, "xz_destroy")));

    static SpeexNative open() {
        if (BINDING == null) return null;
        long state = JNI.callP(BINDING.create);
        return state == 0 ? null : new SpeexNative(state);
    }

    private final ShortBuffer frame = ByteBuffer.allocateDirect(FRAME * Short.BYTES)
            .order(ByteOrder.nativeOrder()).asShortBuffer();
    private final Cleaner.Cleanable cleanup;
    private long handle;

    private SpeexNative(long state) {
        handle = state;
        cleanup = CLEANER.register(this, () -> JNI.callPV(state, BINDING.destroy));
    }

    @Override public synchronized float process(float[] samples) {
        if (handle == 0) throw new IllegalStateException("SpeexDSP closed");
        if (samples.length != FRAME) throw new IllegalArgumentException("Expected 480 samples");
        for (int i = 0; i < FRAME; i++) frame.put(i, (short) Math.round(samples[i]));
        JNI.callPPV(handle, MemoryUtil.memAddress(frame), BINDING.process);
        for (int i = 0; i < FRAME; i++) samples[i] = frame.get(i);
        return 1; // Speex VAD is disabled; no veto on speech or gain.
    }

    @Override public synchronized void close() {
        handle = 0;
        cleanup.clean();
    }
}
