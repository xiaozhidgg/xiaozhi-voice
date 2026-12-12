package com.xiaozhi.voice.audio.opus;

import com.xiaozhi.voice.audio.AudioFormat;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.opus.Opus;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Opus 编解码往返测试。
 *
 * <p>需要 LWJGL Opus native 库。CI 上如果 native 加载失败则整类跳过，
 * 避免因环境问题误判代码有 bug。
 */
class OpusRoundTripTest {

    private static boolean nativesAvailable;

    @BeforeAll
    static void checkNatives() {
        try {
            LwjglOpusEncoder enc = new LwjglOpusEncoder();
            enc.close();
            LwjglOpusDecoder dec = new LwjglOpusDecoder();
            dec.close();
            nativesAvailable = true;
        } catch (LinkageError t) {
            nativesAvailable = false;
        }
    }

    @Test
    void encoderCreatesAndCloses() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        LwjglOpusEncoder enc = new LwjglOpusEncoder();
        assertNotNull(enc);
        enc.close();
    }

    @Test
    void encodeProducesNonEmptyPacket() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        try (LwjglOpusEncoder enc = new LwjglOpusEncoder()) {
            byte[] pcm = sineWave(AudioFormat.FRAME_BYTES);
            byte[] opus = enc.encode(pcm);
            assertTrue(opus.length > 0, "编码结果不应为空");
            assertTrue(opus.length < pcm.length,
                    "Opus 应压缩数据，实际 " + opus.length + " >= " + pcm.length);
        }
    }

    @Test
    void roundTripPreservesFrameLength() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        try (LwjglOpusEncoder enc = new LwjglOpusEncoder();
             LwjglOpusDecoder dec = new LwjglOpusDecoder()) {

            byte[] pcm = sineWave(AudioFormat.FRAME_BYTES);
            byte[] opus = enc.encode(pcm);
            byte[] decoded = dec.decode(opus);

            assertEquals(AudioFormat.FRAME_BYTES, decoded.length,
                    "解码后应还原为一帧的字节数");
        }
    }

    @Test
    void roundTripApproximatesOriginalWaveform() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        try (LwjglOpusEncoder enc = new LwjglOpusEncoder();
             LwjglOpusDecoder dec = new LwjglOpusDecoder()) {

            byte[] pcm = sineWave(AudioFormat.FRAME_BYTES);
            byte[] decoded = dec.decode(enc.encode(pcm));

            // Opus 是有损压缩，不要求逐字节相等，但能量应接近
            double origEnergy = rms(pcm);
            double decEnergy = rms(decoded);
            double ratio = decEnergy / origEnergy;

            assertTrue(ratio > 0.5 && ratio < 2.0,
                    "解码后能量应与原信号接近，实际比值 " + ratio);
        }
    }

    @Test
    void decodingEmptyPacketReturnsSilenceFrame() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        try (LwjglOpusDecoder dec = new LwjglOpusDecoder()) {
            byte[] out = dec.decode(new byte[0]);
            assertEquals(AudioFormat.FRAME_BYTES, out.length);
            assertArrayEquals(new byte[AudioFormat.FRAME_BYTES], out, "空包应解出静音");
        }
    }

    @Test
    void decodingGarbageReturnsValidLength() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        try (LwjglOpusDecoder dec = new LwjglOpusDecoder()) {
            // 随机字节不是合法 Opus 包，应返回静音而不是抛异常
            byte[] garbage = new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF};
            byte[] out = dec.decode(garbage);
            assertEquals(AudioFormat.FRAME_BYTES, out.length,
                    "非法包也应返回固定长度，避免调用方越界");
        }
    }

    @Test
    void hotSwitchAppliesNativeModeAndLimitsEncodedPayload() throws ReflectiveOperationException {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        var handle = LwjglOpusEncoder.class.getDeclaredField("handle");
        handle.setAccessible(true);
        byte[] pcm = new byte[AudioFormat.FRAME_BYTES];
        new Random(23).nextBytes(pcm);
        try (var enc = new LwjglOpusEncoder(256_000, 10, Opus.OPUS_SIGNAL_VOICE);
             var stack = MemoryStack.stackPush()) {
            long state = handle.getLong(enc);
            var application = stack.mallocInt(1);
            for (String mode : new String[]{"VOIP", "AUDIO", "VOIP"}) {
                enc.configure(mode, 256);
                assertEquals(Opus.OPUS_OK, Opus.opus_encoder_ctl(state, Opus.OPUS_GET_APPLICATION(application)));
                assertEquals(mode.equals("VOIP") ? Opus.OPUS_APPLICATION_VOIP : Opus.OPUS_APPLICATION_AUDIO,
                        application.get(0));
                byte[] packet = enc.encode(pcm);
                assertTrue(packet.length > 0 && packet.length <= 256);
                try (var decoder = new LwjglOpusDecoder()) {
                    assertTrue(rms(decoder.decode(packet)) > 0, "限制长度仍应生成有效 Opus 帧");
                }
                enc.configure(mode, 1400);
                int size = enc.encode(pcm).length;
                assertTrue(size > 256 && size <= 1275, "放宽 MTU 后应能输出更长的帧");
            }
        }
    }

    @Test
    void resetClearsPreviousSessionLookahead() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        try (var enc = new LwjglOpusEncoder(); var fresh = new LwjglOpusEncoder()) {
            enc.configure("VOIP", 256);
            fresh.configure("VOIP", 256);
            enc.encode(sineWave(AudioFormat.FRAME_BYTES));
            enc.reset();
            byte[] silence = new byte[AudioFormat.FRAME_BYTES];
            assertArrayEquals(fresh.encode(silence), enc.encode(silence));
        }
    }

    @Test
    void encoderHandlesShortInput() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        try (LwjglOpusEncoder enc = new LwjglOpusEncoder()) {
            // 不足一帧的输入应补零而非抛异常
            byte[] shortPcm = new byte[100];
            byte[] opus = enc.encode(shortPcm);
            assertTrue(opus.length > 0, "短输入也应能编码");
        }
    }

    @Test
    void closeIsIdempotent() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        LwjglOpusEncoder enc = new LwjglOpusEncoder();
        enc.close();
        enc.close();  // 重复关闭不应抛异常
    }

    @Test
    void silencePacketIsNotEmpty() {
        assumeTrue(nativesAvailable, "LWJGL Opus native 不可用");
        try (LwjglOpusEncoder enc = new LwjglOpusEncoder()) {
            assertTrue(enc.silence().length > 0);
        }
    }

    // ── 辅助 ────────────────────────────────────────────────

    /** 生成 440Hz 正弦波，用于测试编解码。 */
    private static byte[] sineWave(int bytes) {
        int samples = bytes / 2;
        byte[] out = new byte[bytes];
        for (int i = 0; i < samples; i++) {
            double t = (double) i / AudioFormat.SAMPLE_RATE;
            short v = (short) (Math.sin(2 * Math.PI * 440 * t) * 8000);
            out[i * 2] = (byte) (v & 0xFF);
            out[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    private static double rms(byte[] pcm) {
        long sum = 0;
        int count = pcm.length / 2;
        for (int i = 0; i < count; i++) {
            short v = (short) ((pcm[i * 2] & 0xFF) | (pcm[i * 2 + 1] << 8));
            sum += (long) v * v;
        }
        return Math.sqrt((double) sum / count);
    }
}
