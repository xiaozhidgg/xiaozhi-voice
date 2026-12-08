package com.xiaozhi.voice.audio.util;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 音量计算与 PCM 处理测试。 */
class AudioUtilTest {

    @Test
    void volumeMultiplierIsUnityAt100() {
        int m = AudioUtil.calculateVolumeMultiplier(100);
        // tan 曲线在 100 时约等于 10000，允许小幅偏差
        assertTrue(Math.abs(m - 10000) < 500,
                "音量 100 的倍率应接近 10000，实际 " + m);
    }

    @Test
    void volumeMultiplierIncreasesWithVolume() {
        int low = AudioUtil.calculateVolumeMultiplier(20);
        int mid = AudioUtil.calculateVolumeMultiplier(60);
        int high = AudioUtil.calculateVolumeMultiplier(100);
        assertTrue(low < mid && mid < high,
                "倍率应随音量单调递增：l=" + low + " m=" + mid + " h=" + high);
    }

    @Test
    void changeVolumeAt100IsNoOp() {
        byte[] pcm = pcmOf((short) 1000, (short) -1000);
        byte[] copy = pcm.clone();
        AudioUtil.changeVolume(pcm, 100, AudioUtil.calculateVolumeMultiplier(100));
        // volume==100 时直接返回，内容不变
        assertTrue(java.util.Arrays.equals(copy, pcm));
    }

    @Test
    void changeVolumeScalesSamples() {
        byte[] pcm = pcmOf((short) 10000, (short) -10000);
        AudioUtil.changeVolume(pcm, 5000);  // 0.5 倍
        short[] out = shortsOf(pcm);
        assertEquals(5000, out[0], 2);
        assertEquals(-5000, out[1], 2);
    }

    @Test
    void changeVolumeClampsOverflow() {
        // 最大正值 × 2 倍，必须钳制到 Short.MAX_VALUE 而非回绕成负数
        byte[] pcm = pcmOf(Short.MAX_VALUE, Short.MIN_VALUE);
        AudioUtil.changeVolume(pcm, 20000);  // 2 倍
        short[] out = shortsOf(pcm);
        assertEquals(Short.MAX_VALUE, out[0], "正溢出应钳制到 MAX_VALUE");
        assertEquals(Short.MIN_VALUE, out[1], "负溢出应钳制到 MIN_VALUE");
    }

    @Test
    void javasoundFormatMatchesConstants() {
        javax.sound.sampled.AudioFormat fmt = AudioUtil.javasoundFormat();
        assertEquals(48000F, fmt.getSampleRate());
        assertEquals(16, fmt.getSampleSizeInBits());
        assertEquals(2, fmt.getChannels());
        assertTrue(fmt.isBigEndian() == false, "应为小端序");
    }

    @Test
    void findAudioDevicesReturnsNonNullList() {
        // CI 上可能没有任何音频设备，但必须返回空列表而非 null
        assertNotNull(AudioUtil.findAudioDevices(
                new javax.sound.sampled.DataLine.Info(
                        javax.sound.sampled.TargetDataLine.class,
                        AudioUtil.javasoundFormat())));
    }

    // ── 辅助 ────────────────────────────────────────────────

    private static byte[] pcmOf(short... samples) {
        ByteBuffer buf = ByteBuffer.allocate(samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (short s : samples) {
            buf.putShort(s);
        }
        return buf.array();
    }

    private static short[] shortsOf(byte[] pcm) {
        ShortBuffer sb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        short[] out = new short[sb.remaining()];
        sb.get(out);
        return out;
    }
}
