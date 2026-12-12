package com.xiaozhi.voice.audio.filter;

import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.SharedLibrary;

import java.lang.ref.Cleaner;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import static com.xiaozhi.voice.audio.filter.DspLibrary.symbol;

/** Client only. No JNI shim or additional Java dependency: LWJGL already exposes the C ABI. */
final class RnnoiseNative implements MicDenoiser.Inference {
    private static final int FRAME = 480;
    private static final Cleaner CLEANER = Cleaner.create();
    private static final Binding BINDING = load();

    private record Binding(SharedLibrary library, long create, long process, long destroy) { }

    private static Binding load() {
        if (Boolean.getBoolean("xiaozhi.voice.disableRnnoise")) return null;
        return DspLibrary.load("rnnoise", lib -> {
            if (JNI.callI(symbol(lib, "rnnoise_get_frame_size")) != FRAME) {
                throw new UnsatisfiedLinkError("RNNoise frame size");
            }
            Binding binding = new Binding(lib, symbol(lib, "rnnoise_create"),
                    symbol(lib, "rnnoise_process_frame"), symbol(lib, "rnnoise_destroy"));
            // v0.1.1 lazily initializes global FFT tables without a lock. Java class initialization
            // serializes this first silent frame; only the tables, never speech history, are shared.
            long state = JNI.callPP(0L, binding.create);
            if (state == 0) throw new IllegalStateException("RNNoise initialization failed");
            try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
                long silence = MemoryUtil.memAddress(stack.callocFloat(FRAME));
                JNI.callPPPF(state, silence, silence, binding.process);
            } finally {
                JNI.callPV(state, binding.destroy);
            }
            return binding;
        });
    }

    static RnnoiseNative open() {
        if (BINDING == null) return null;
        long state = JNI.callPP(0L, BINDING.create);
        return state == 0 ? null : new RnnoiseNative(state);
    }

    private final FloatBuffer frame = ByteBuffer.allocateDirect(FRAME * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final Cleaner.Cleanable cleanup;
    private long handle;

    private RnnoiseNative(long state) {
        handle = state;
        cleanup = CLEANER.register(this, () -> JNI.callPV(state, BINDING.destroy));
    }

    @Override public synchronized float process(float[] samples) {
        if (handle == 0) throw new IllegalStateException("RNNoise closed");
        if (samples.length != FRAME) throw new IllegalArgumentException("Expected 480 samples");
        frame.put(0, samples);
        long ptr = MemoryUtil.memAddress(frame);
        float speech = JNI.callPPPF(handle, ptr, ptr, BINDING.process);
        frame.get(0, samples);
        return speech;
    }

    @Override public synchronized void close() {
        handle = 0;
        cleanup.clean();
    }
}
