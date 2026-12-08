package com.xiaozhi.voice.audio.api;

/**
 * Opus 解码器。
 *
 * <p>接口设计改编自 MC-U-Team/Voice-Chat（Apache-2.0）。
 */
public interface OpusDecoder extends SafeCloseable {

    /**
     * 解码一个 Opus 包。
     *
     * @param opus Opus 编码数据
     * @return 长度为 {@code AudioFormat.FRAME_BYTES}（3840）的 16-bit LE 立体声 PCM；
     *         解码失败返回静音帧（全零）
     */
    byte[] decode(byte[] opus);
}
