package com.xiaozhi.voice.audio.spatial;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.SafeCloseable;
import com.xiaozhi.voice.audio.util.AudioUtil;
import org.lwjgl.openal.AL10;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 一个 3D 声源（对应一个说话者）。
 *
 * <p>流式播放：预分配若干 OpenAL buffer，播放时轮流填充。
 * 每个说话者一个实例，位置随玩家坐标更新，OpenAL 自动负责方位与距离衰减。
 *
 * <p>为什么用流式而非一次性加载：语音是实时流，没有确定的结束点，
 * 必须边收边播。
 */
public class SpatialSource implements SafeCloseable {

    /** 容纳 50 ms 游戏 tick 批量提交的帧以及短时到包抖动；并不预填整个缓冲。 */
    private static final int BUFFER_COUNT = 6;
    private static final int START_FRAMES = 2;
    private static final long START_WAIT_NANOS = 40_000_000L;
    private long pendingSinceNanos;

    private final int sourceId;
    private final int[] buffers = new int[BUFFER_COUNT];
    private final Deque<Integer> freeBuffers = new ArrayDeque<>();

    private volatile float gain = 1.0F;
    private volatile double x;
    private volatile double y;
    private volatile double z;
    private volatile float maxDistance = 48F;
    private volatile boolean closed;
    private volatile boolean everQueued;
    private volatile long lastPacketTime;

    public SpatialSource() {
        sourceId = AL10.alGenSources();
        checkError("alGenSources");

        for (int i = 0; i < BUFFER_COUNT; i++) {
            buffers[i] = AL10.alGenBuffers();
            freeBuffers.push(buffers[i]);
        }
        checkError("alGenBuffers");

        applyPosition();
        AL10.alSourcef(sourceId, AL10.AL_GAIN, gain);
        // 用 OpenAL 内置线性衰减：distance=0 时 1.0，distance>=maxDistance 时 0
        AL10.alSourcef(sourceId, AL10.AL_REFERENCE_DISTANCE, 0F);
        // rolloff = 0：关掉 OpenAL 内置的距离衰减。
        // 衰减完全由 Attenuation 模型算好、通过 AL_GAIN 设置，
        // 否则换模型（线性/反比/阈值）不会有任何效果。
        // 3D 定位（左右声道、方向感）不受影响，那由 position 决定。
        AL10.alSourcef(sourceId, AL10.AL_ROLLOFF_FACTOR, 0F);
        AL10.alSourcef(sourceId, AL10.AL_MAX_DISTANCE, maxDistance);
        AL10.alSourcei(sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
        AL10.alSourcei(sourceId, AL10.AL_LOOPING, AL10.AL_FALSE);
    }

    /** 更新声源位置。 */
    public void setPosition(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
        if (!closed) {
            applyPosition();
        }
    }

    private void applyPosition() {
        AL10.alSource3f(sourceId, AL10.AL_POSITION, (float) x, (float) y, (float) z);
    }

    /** 设置服务端下发的可听距离，作为 OpenAL 的最大距离。 */
    public void setMaxDistance(float maxDistance) {
        this.maxDistance = Math.max(1F, maxDistance);
        if (!closed) {
            AL10.alSourcef(sourceId, AL10.AL_MAX_DISTANCE, this.maxDistance);
        }
    }

    /** OpenAL handles attenuation up to unity; gains above unity are applied to PCM when queued. */
    public void setGain(float gain) {
        this.gain = Math.max(0F, Math.min(2.25F, gain));
        if (!closed) {
            AL10.alSourcef(sourceId, AL10.AL_GAIN, Math.min(1F, this.gain));
        }
    }

    /**
     * 投递一帧 PCM 数据（已解码的 16-bit LE 立体声）。
     *
     * <p>若所有 buffer 都在使用中（播放跟不上投递），丢弃这一帧。
     * 语音场景下丢帧比累积延迟好。
     */
    public boolean queuePcm(byte[] pcm) {
        if (closed || pcm == null || pcm.length < 2 || (pcm.length & 1) != 0) {
            return false;
        }
        recycleProcessedBuffers();
        if (AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE) == AL10.AL_STOPPED) AL10.alSourceRewind(sourceId);

        Integer bufferId = freeBuffers.poll();
        if (bufferId == null) {
            // 没有空闲 buffer，说明播放积压，丢弃当前帧
            return false;
        }

        // alBufferData 只接受 ByteBuffer / ShortBuffer / 数组类型中的
        // short[] / int[] / float[]，不收 byte[]，所以这里包成直接缓冲区。
        // 用 memAlloc + memFree 而非 ByteBuffer.allocate，避免额外一次堆拷贝。
        java.nio.ByteBuffer buf = org.lwjgl.system.MemoryUtil.memAlloc(pcm.length);
        try {
            float currentGain = gain;
            if (currentGain <= 1F) {
                buf.put(pcm);
            } else {
                buf.order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i + 1 < pcm.length; i += 2) {
                    short sample = (short) ((pcm[i] & 255) | (pcm[i + 1] << 8));
                    buf.putShort(AudioUtil.scaleSample(sample, currentGain));
                }
            }
            buf.flip();
            AL10.alBufferData(bufferId, AL10.AL_FORMAT_STEREO16, buf, AudioFormat.SAMPLE_RATE);
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(buf);
        }
        AL10.alSourceQueueBuffers(sourceId, bufferId);
        // buffer 一旦入队就不能再复用，必须等 OpenAL 标记 processed 后由
        // recycleProcessedBuffers() 归还到 freeBuffers，所以这里不做 push。

        servicePlayback(System.nanoTime());
        everQueued = true;
        lastPacketTime = System.currentTimeMillis();
        return true;
    }

    /** Start/restart with two frames when available; a lone frame also plays on the next tick. */
    void servicePlayback(long now) {
        if (closed) return;
        if (AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING) {
            pendingSinceNanos = 0;
            return;
        }
        recycleProcessedBuffers();
        int queued = AL10.alGetSourcei(sourceId, AL10.AL_BUFFERS_QUEUED);
        if (queued == 0) { pendingSinceNanos = 0; return; }
        if (pendingSinceNanos == 0) pendingSinceNanos = now;
        if (queued >= START_FRAMES || now - pendingSinceNanos >= START_WAIT_NANOS) {
            AL10.alSourcePlay(sourceId);
            pendingSinceNanos = 0;
        }
    }

    /**
     * 回收已播放完的 buffer。
     *
     * <p>OpenAL 的机制：source 播放完一个 buffer 后会把它标记为 processed，
     * 必须由应用主动 unqueue 才能重新填充。
     */
    private void recycleProcessedBuffers() {
        int processed = AL10.alGetSourcei(sourceId, AL10.AL_BUFFERS_PROCESSED);
        while (processed-- > 0) {
            int bufferId = AL10.alSourceUnqueueBuffers(sourceId);
            if (bufferId != 0) {
                freeBuffers.push(bufferId);
            }
        }
    }

    /** 清空队列（玩家停止说话或离开时）。 */
    public void flush() {
        pendingSinceNanos = 0;
        if (closed) {
            return;
        }
        AL10.alSourceStop(sourceId);
        int queued = AL10.alGetSourcei(sourceId, AL10.AL_BUFFERS_QUEUED);
        while (queued-- > 0) {
            int bufferId = AL10.alSourceUnqueueBuffers(sourceId);
            if (bufferId != 0) {
                freeBuffers.push(bufferId);
            }
        }
    }

    /** 是否正在播放。 */
    public boolean isPlaying() {
        return !closed && AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING;
    }

    /** 距上次收到数据的时间（毫秒）。 */
    public long millisSinceLastPacket() {
        return System.currentTimeMillis() - lastPacketTime;
    }

    /** 是否已无数据且静默超过阈值。 */
    public boolean isIdle(long timeoutMs) {
        if (!everQueued) {
            return true;
        }
        return !isPlaying() && millisSinceLastPacket() > timeoutMs;
    }

    private static void checkError(String where) {
        int err = AL10.alGetError();
        if (err != AL10.AL_NO_ERROR) {
            throw new IllegalStateException("OpenAL 错误 " + err + " 于 " + where);
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            AL10.alSourceStop(sourceId);
            int queued = AL10.alGetSourcei(sourceId, AL10.AL_BUFFERS_QUEUED);
            while (queued-- > 0) {
                AL10.alSourceUnqueueBuffers(sourceId);
            }
            AL10.alDeleteBuffers(buffers);
            AL10.alDeleteSources(sourceId);
        } catch (Exception ignored) {
            // 上下文可能已销毁，忽略
        }
    }
}
