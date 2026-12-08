package com.xiaozhi.voice.audio;

/**
 * 音频格式常量。
 *
 * <p>全项目统一的音频参数，不可随意改动——服务端与客户端必须一致，
 * 否则 Opus 编解码会失败。
 */
public final class AudioFormat {

    /** 采样率：48 kHz（Opus 标准要求）。 */
    public static final int SAMPLE_RATE = 48000;
    /** 声道数：立体声。 */
    public static final int CHANNELS = 2;
    /** 位深：16-bit。 */
    public static final int BITS_PER_SAMPLE = 16;
    /** 帧时长：20 毫秒。 */
    public static final int FRAME_MILLIS = 20;

    /** 每帧采样数：48000 * 20 / 1000 = 960。 */
    public static final int FRAME_SIZE = SAMPLE_RATE * FRAME_MILLIS / 1000;
    /** 每帧 PCM 字节数：960 采样 × 2 声道 × 2 字节 = 3840。 */
    public static final int FRAME_BYTES = FRAME_SIZE * CHANNELS * (BITS_PER_SAMPLE / 8);

    private AudioFormat() {
    }
}
