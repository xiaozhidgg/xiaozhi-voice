package com.xiaozhi.voice.audio.spatial;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.SafeCloseable;
import com.xiaozhi.voice.audio.util.AudioUtil;
import org.lwjgl.openal.AL10;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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
    private long pendingSinceNanos, lastQueuedNanos;
    private static final long NEW_UTTERANCE_NANOS = 200_000_000L;
    private boolean group;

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

    /** 同一 OpenAL 队列只允许一种声道布局。切频道时先丢弃旧队列再改变定位方式。 */
    void setGroup(boolean group) {
        if (closed || this.group == group) return;
        flush();
        this.group = group;
        AL10.alSourcei(sourceId, AL10.AL_SOURCE_RELATIVE, group ? AL10.AL_TRUE : AL10.AL_FALSE);
        applyPosition();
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
        if (group) AL10.alSource3f(sourceId, AL10.AL_POSITION, 0F, 0F, 0F);
        else AL10.alSource3f(sourceId, AL10.AL_POSITION, (float) x, (float) y, (float) z);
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
        if (closed || pcm == null || pcm.length < 4 || (pcm.length & 3) != 0) {
            return false;
        }
        recycleProcessedBuffers();
        if (AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE) == AL10.AL_STOPPED) AL10.alSourceRewind(sourceId);

        Integer bufferId = freeBuffers.poll();
        if (bufferId == null) {
            // 没有空闲 buffer，说明播放积压，丢弃当前帧
            return false;
        }

        // OpenAL 默认只对单声道做 3D 定位；群组保留立体声，与听者同位。
        ByteBuffer buf = MemoryUtil.memAlloc(group ? pcm.length : pcm.length / 2);
        try {
            writePcm(buf, pcm, group, gain);
            buf.flip();
            int format = group ? AL10.AL_FORMAT_STEREO16 : AL10.AL_FORMAT_MONO16;
            AL10.alBufferData(bufferId, format, buf, AudioFormat.SAMPLE_RATE);
            if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                freeBuffers.push(bufferId);
                return false;
            }
        } finally {
            MemoryUtil.memFree(buf);
        }
        AL10.alSourceQueueBuffers(sourceId, bufferId);
        if (AL10.alGetError() != AL10.AL_NO_ERROR) {
            freeBuffers.push(bufferId);
            return false;
        }

        long now = System.nanoTime();
        servicePlayback(now);
        lastQueuedNanos = now;
        everQueued = true;
        lastPacketTime = System.currentTimeMillis();
        return true;
    }

    static void writePcm(ByteBuffer out, byte[] pcm, boolean group, float gain) {
        out.order(ByteOrder.nativeOrder());
        float boost = Math.max(1F, gain); // 小于 1 的部分已由 AL_GAIN 处理
        if (group && boost == 1F && ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN) {
            out.put(pcm);
            return;
        }
        for (int i = 0; i < pcm.length; i += 4) {
            short left = (short) ((pcm[i] & 255) | (pcm[i + 1] << 8));
            short right = (short) ((pcm[i + 2] & 255) | (pcm[i + 3] << 8));
            if (group) {
                out.putShort(AudioUtil.scaleSample(left, boost));
                out.putShort(AudioUtil.scaleSample(right, boost));
            } else {
                out.putShort(AudioUtil.scaleSample((short) ((left + right) / 2), boost));
            }
        }
    }

    /** 首句和停顿后立即起播；连续语音中欠载则恢复两帧抗抖缓冲。 */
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
        if (lastQueuedNanos == 0 || now - lastQueuedNanos >= NEW_UTTERANCE_NANOS
                || queued >= START_FRAMES || now - pendingSinceNanos >= START_WAIT_NANOS) {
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
        pendingSinceNanos = lastQueuedNanos = 0;
        if (closed) {
            return;
        }
        AL10.alSourceStop(sourceId);
        // 首帧预缓冲时 source 仍为 AL_INITIAL，stop 后也没有 processed 缓冲可逐个出队。
        // 在 INITIAL / STOPPED 上设置 AL_BUFFER=0 可一次解绑整个流式队列。
        AL10.alSourcei(sourceId, AL10.AL_BUFFER, 0);
        checkError("clear streaming queue");
        freeBuffers.clear();
        for (int buffer : buffers) freeBuffers.push(buffer);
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
            // 删除声源也会解除预缓冲中尚未播放的 buffer 引用。
            AL10.alDeleteSources(sourceId);
            AL10.alDeleteBuffers(buffers);
        } catch (Exception ignored) {
            // 上下文可能已销毁，忽略
        }
    }
}
