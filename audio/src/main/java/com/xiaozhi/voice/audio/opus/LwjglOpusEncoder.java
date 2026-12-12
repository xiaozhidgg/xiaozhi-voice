package com.xiaozhi.voice.audio.opus;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.OpusEncoder;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.opus.Opus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/**
 * 基于 LWJGL Opus 绑定的编码器。
 *
 * <p>改编自 MC-U-Team/Voice-Chat 的 {@code PcmOpusEncoder}（Apache-2.0），修改点：
 * <ul>
 *   <li>用 {@link AudioFormat} 常量替代硬编码，避免与服务端参数不一致</li>
 *   <li>检查 {@code opus_encoder_create} 返回值，创建失败明确报错（原版会静默得到 0 句柄）</li>
 *   <li>检查 {@code opus_encode} 返回的负值（编码失败），返回空数组而非越界</li>
 *   <li>输入长度校验，不足补零、超出截断，避免 {@code BufferOverflowException}</li>
 * </ul>
 */
public class LwjglOpusEncoder implements OpusEncoder {

    private static final int MAX_PACKET_BYTES = 1275;

    private final long handle;
    private final ByteBuffer pcmBuffer;
    private final ShortBuffer pcmShorts;
    private final ByteBuffer outBuffer;
    private volatile boolean closed;
    private int packetLimit = MAX_PACKET_BYTES;
    private int application = Opus.OPUS_APPLICATION_AUDIO;
    private int signal;

    public LwjglOpusEncoder(int bitrate, int complexity, int signal) {
        this.handle = Opus.opus_encoder_create(
                AudioFormat.SAMPLE_RATE,
                AudioFormat.CHANNELS,
                application,
                (java.nio.IntBuffer) null);

        if (handle == 0L) {
            throw new IllegalStateException("opus_encoder_create 失败");
        }

        try {
            checkCtl(Opus.opus_encoder_ctl(handle, Opus.OPUS_SET_BITRATE(bitrate)));
            checkCtl(Opus.opus_encoder_ctl(handle, Opus.OPUS_SET_COMPLEXITY(complexity)));
            checkCtl(Opus.opus_encoder_ctl(handle, Opus.OPUS_SET_SIGNAL(signal)));
            this.signal = signal;
        } catch (RuntimeException failure) {
            Opus.opus_encoder_destroy(handle);
            throw failure;
        }

        // PCM 输入缓冲：一帧的字节数
        this.pcmBuffer = MemoryUtil.memCalloc(AudioFormat.FRAME_BYTES);
        this.pcmBuffer.order(ByteOrder.LITTLE_ENDIAN);
        this.pcmShorts = pcmBuffer.asShortBuffer();

        // Opus 输出缓冲
        this.outBuffer = MemoryUtil.memCalloc(MAX_PACKET_BYTES);
    }

    /** 语音优化的默认配置。 */
    public LwjglOpusEncoder() {
        this(48_000, 10, Opus.OPUS_SIGNAL_VOICE);
    }

    private static void checkCtl(int result) {
        if (result != Opus.OPUS_OK) throw new IllegalStateException("opus_encoder_ctl: " + result);
    }

    @Override
    public void reset() {
        if (!closed) checkCtl(Opus.opus_encoder_ctl(handle, Opus.OPUS_RESET_STATE));
    }

    @Override
    public void configure(String codec, int mtuSize) {
        if (closed) return;
        boolean audio = "AUDIO".equalsIgnoreCase(codec);
        int nextApplication = audio ? Opus.OPUS_APPLICATION_AUDIO : Opus.OPUS_APPLICATION_VOIP;
        int nextSignal = audio ? Opus.OPUS_AUTO : Opus.OPUS_SIGNAL_VOICE;
        if (nextApplication != application || nextSignal != signal) {
            // 部分 libopus 版本仅允许在首帧之前切换 application。单改 MTU 不重置历史。
            reset();
            checkCtl(Opus.opus_encoder_ctl(handle, Opus.OPUS_SET_APPLICATION(nextApplication)));
            checkCtl(Opus.opus_encoder_ctl(handle, Opus.OPUS_SET_SIGNAL(nextSignal)));
            application = nextApplication;
            signal = nextSignal;
        }
        packetLimit = Math.max(256, Math.min(MAX_PACKET_BYTES, mtuSize));
    }

    @Override
    public byte[] encode(byte[] pcm) {
        if (closed || pcm == null) {
            return new byte[0];
        }
        try {
            pcmBuffer.clear();
            // 输入不足一帧时补零，超出时截断，避免 BufferOverflow
            int copyLen = Math.min(pcm.length, AudioFormat.FRAME_BYTES);
            pcmBuffer.put(pcm, 0, copyLen);
            if (copyLen < AudioFormat.FRAME_BYTES) {
                for (int i = copyLen; i < AudioFormat.FRAME_BYTES; i++) {
                    pcmBuffer.put(i, (byte) 0);
                }
            }
            pcmShorts.clear();
            // LWJGL 把 remaining() 传给 max_data_bytes，不能截断已编码的 Opus 包。
            outBuffer.clear().limit(packetLimit);

            int encoded = Opus.opus_encode(handle, pcmShorts, AudioFormat.FRAME_SIZE, outBuffer);
            if (encoded <= 0) {
                // 负值是 Opus 错误码
                return new byte[0];
            }

            byte[] result = new byte[encoded];
            outBuffer.get(result);
            return result;
        } catch (Exception e) {
            return new byte[0];
        }
    }

    @Override
    public byte[] silence() {
        // Opus 官方推荐的 1 字节静音帧（DTX）。
        // 解码 0 长度包也会产生一帧静音，但某些实现要求非空，故用这个最短有效包。
        return new byte[]{(byte) 0xF8, (byte) 0xFF, (byte) 0xFE};
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Opus.opus_encoder_destroy(handle);
        MemoryUtil.memFree(pcmBuffer);
        MemoryUtil.memFree(outBuffer);
    }
}
