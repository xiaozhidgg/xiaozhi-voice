package com.xiaozhi.voice.audio;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 音频格式常量校验：服务端与客户端必须一致，否则 Opus 编解码会失败。 */
class AudioFormatTest {

    @Test
    void frameSizeMatchesSampleRate() {
        // 48000 Hz × 20ms = 960 采样
        assertEquals(960, AudioFormat.FRAME_SIZE);
    }

    @Test
    void frameBytesMatchesPcmLayout() {
        // 960 采样 × 2 声道 × 2 字节
        assertEquals(3840, AudioFormat.FRAME_BYTES);
    }

    @Test
    void sampleRateIsOpusNative() {
        // Opus 原生支持 48kHz，其他采样率需要重采样
        assertEquals(48000, AudioFormat.SAMPLE_RATE);
    }

    @Test
    void stereoIsTwoChannels() {
        assertEquals(2, AudioFormat.CHANNELS);
    }

    @Test
    void frameDurationIs20ms() {
        // 20ms 是 Opus 推荐帧长，兼顾延迟与压缩率
        assertEquals(20, AudioFormat.FRAME_MILLIS);
        assertTrue(AudioFormat.FRAME_MILLIS >= 10 && AudioFormat.FRAME_MILLIS <= 60,
                "帧长应在 Opus 支持的 10~60ms 范围内");
    }
}
