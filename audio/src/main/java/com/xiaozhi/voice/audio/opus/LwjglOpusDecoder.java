package com.xiaozhi.voice.audio.opus;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.OpusDecoder;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.opus.Opus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/**
 * 基于 LWJGL Opus 绑定的解码器。
 *
 * <p>改编自 MC-U-Team/Voice-Chat 的 {@code PcmOpusDecoder}（Apache-2.0），修改点：
 * <ul>
 *   <li>检查 {@code opus_decoder_create} 返回值</li>
 *   <li>检查 {@code opus_decode} 返回的采样数（负值为错误），失败时输出静音帧</li>
 *   <li>输入长度上限防护，避免 {@code BufferOverflowException} 导致线程崩溃</li>
 *   <li>输出长度固定为 {@code AudioFormat.FRAME_BYTES}，调用方无需判断</li>
 * </ul>
 */
public class LwjglOpusDecoder implements OpusDecoder {

    private static final int MAX_PACKET_BYTES = 1275;

    private final long handle;
    private final ByteBuffer inBuffer;
    private final ByteBuffer pcmBuffer;
    private final ShortBuffer pcmShorts;
    private volatile boolean closed;

    /** 解码失败时返回的静音帧（复用同一实例，避免频繁分配）。 */
    private final byte[] silenceFrame = new byte[AudioFormat.FRAME_BYTES];

    public LwjglOpusDecoder() {
        this.handle = Opus.opus_decoder_create(
                AudioFormat.SAMPLE_RATE,
                AudioFormat.CHANNELS,
                (java.nio.IntBuffer) null);

        if (handle == 0L) {
            throw new IllegalStateException("opus_decoder_create 失败");
        }

        this.inBuffer = MemoryUtil.memCalloc(MAX_PACKET_BYTES);
        this.pcmBuffer = MemoryUtil.memCalloc(AudioFormat.FRAME_BYTES);
        this.pcmBuffer.order(ByteOrder.LITTLE_ENDIAN);
        this.pcmShorts = pcmBuffer.asShortBuffer();
    }

    @Override
    public byte[] decode(byte[] opus) {
        if (closed || opus == null || opus.length == 0) {
            return silenceFrame;
        }
        if (opus.length > MAX_PACKET_BYTES) {
            // 超长包直接丢弃：正常 Opus 语音包不会超过 MTU
            return silenceFrame;
        }
        try {
            inBuffer.clear();
            inBuffer.put(opus);
            inBuffer.flip();

            pcmBuffer.clear();
            pcmShorts.clear();

            int samples = Opus.opus_decode(
                    handle, inBuffer, pcmShorts, AudioFormat.FRAME_SIZE, 0);

            if (samples <= 0) {
                return silenceFrame;
            }

            byte[] result = new byte[AudioFormat.FRAME_BYTES];
            pcmBuffer.clear();
            pcmBuffer.get(result);
            return result;
        } catch (Exception e) {
            return silenceFrame;
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Opus.opus_decoder_destroy(handle);
        MemoryUtil.memFree(inBuffer);
        MemoryUtil.memFree(pcmBuffer);
    }
}
