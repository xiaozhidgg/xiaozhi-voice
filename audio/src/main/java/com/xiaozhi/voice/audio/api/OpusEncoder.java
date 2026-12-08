package com.xiaozhi.voice.audio.api;

/**
 * Opus 编码器。
 *
 * <p>接口设计改编自 MC-U-Team/Voice-Chat（Apache-2.0）。
 */
public interface OpusEncoder extends SafeCloseable {

    /**
     * 编码一帧 PCM。
     *
     * @param pcm 长度为 {@code AudioFormat.FRAME_BYTES}（3840）的 16-bit LE 立体声 PCM
     * @return Opus 编码后的字节；失败返回空数组
     */
    byte[] encode(byte[] pcm);

    /**
     * 生成静音帧，用于结束一段语音。
     *
     * @return Opus 静音包
     */
    byte[] silence();
}
