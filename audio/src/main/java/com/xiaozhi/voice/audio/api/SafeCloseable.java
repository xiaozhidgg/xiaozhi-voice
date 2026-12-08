package com.xiaozhi.voice.audio.api;

/**
 * 可关闭资源，不抛受检异常。
 *
 * <p>改编自 MC-U-Team/Voice-Chat（Apache-2.0）。
 */
public interface SafeCloseable extends AutoCloseable {

    @Override
    void close();
}
