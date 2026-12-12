package com.xiaozhi.voice.audio.filter;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class RnnoiseNativeTest {
    @Test void windowsCacheReusesOnlyTheBundledBytes(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws java.io.IOException {
        byte[] lib = {4, 7, 1};
        var first = DspLibrary.windowsLibrary("rnnoise", dir, lib);
        assertEquals(first, DspLibrary.windowsLibrary("rnnoise", dir, lib));
        try (var files = java.nio.file.Files.list(dir)) { assertEquals(1, files.count()); }
        java.nio.file.Files.write(first, new byte[]{4, 7, 2});
        assertThrows(java.io.IOException.class, () -> DspLibrary.windowsLibrary("rnnoise", dir, lib));
        assertNotEquals(first, DspLibrary.windowsLibrary("rnnoise", dir, new byte[]{4, 7, 3}));
    }

    @Test void platformSelection() {
        assertEquals("windows-x64/rnnoise.dll", DspLibrary.resource("rnnoise", "Windows 11", "amd64"));
        assertEquals("linux-x64/librnnoise.so", DspLibrary.resource("rnnoise", "Linux", "x86_64"));
        assertEquals("macos-arm64/librnnoise.dylib", DspLibrary.resource("rnnoise", "Mac OS X", "aarch64"));
        assertNull(DspLibrary.resource("rnnoise", "Windows 11", "aarch64"));
        assertNull(DspLibrary.resource("rnnoise", "Linux", "x86"));
    }

    @Test void bundledModelSuppressesNoiseAndIsolatesStreams() {
        String platform = DspLibrary.resource("rnnoise", System.getProperty("os.name"), System.getProperty("os.arch"));
        if (platform == null || Boolean.getBoolean("xiaozhi.voice.disableRnnoise")) {
            assertNull(RnnoiseNative.open());
            return;
        }
        try (var model = RnnoiseNative.open(); var other = RnnoiseNative.open()) {
            assertNotNull(model, platform);
            assertNotNull(other);
            assertThrows(IllegalArgumentException.class, () -> model.process(new float[479]));
            Random rng = new Random(47);
            float[] samples = new float[480];
            double before = 0, after = 0;
            for (int n = 0; n < 300; n++) {
                for (int i = 0; i < samples.length; i++) {
                    samples[i] = (float) (650 * rng.nextGaussian() + 900 * Math.sin(2 * Math.PI * 120 * (480*n+i) / 48000));
                    if (n >= 100) before += samples[i] * samples[i];
                }
                float p = model.process(samples);
                assertTrue(p >= 0 && p <= 1);
                if (n >= 100) for (float s : samples) after += s * s;
            }
            double reduction = 10 * Math.log10(before / after);
            System.out.printf(java.util.Locale.ROOT, "RNNoise stationary noise: %.2f dB%n", reduction);
            assertTrue(reduction > 6 && Double.isFinite(reduction));
            Arrays.fill(samples, 0);
            other.process(samples);
            for (float s : samples) assertEquals(0f, s, .01f);
            model.close();
            assertThrows(IllegalStateException.class, () -> model.process(samples));
        }
    }
}
