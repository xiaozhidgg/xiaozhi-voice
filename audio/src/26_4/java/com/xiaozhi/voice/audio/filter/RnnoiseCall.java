package com.xiaozhi.voice.audio.filter;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;

/** LWJGL 3.4 no longer exposes JNI.callPPPF. Use the JDK's C ABI for this signature. */
final class RnnoiseCall {
    private static final MethodHandle PROCESS = Linker.nativeLinker().downcallHandle(
            FunctionDescriptor.of(JAVA_FLOAT, ADDRESS, ADDRESS, ADDRESS));

    static float process(long state, long output, long input, long function) {
        try {
            return (float) PROCESS.invokeExact(MemorySegment.ofAddress(function), MemorySegment.ofAddress(state),
                    MemorySegment.ofAddress(output), MemorySegment.ofAddress(input));
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("RNNoise downcall failed", e);
        }
    }
}
