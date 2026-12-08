package com.xiaozhi.voice.audio.spatial;

import com.xiaozhi.voice.audio.api.SafeCloseable;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.ALCCapabilities;
import org.lwjgl.openal.ALCapabilities;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.lwjgl.openal.ALC10.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * OpenAL 设备与上下文管理。
 *
 * <p>为什么需要它：复用的 {@code audio-client} 用 {@code javax.sound} 的
 * {@code SourceDataLine} 只能做平面播放，无法定位声源。3D 空间音频必须用 OpenAL。
 *
 * <p>生命周期：{@link #create()} → 使用 → {@link #close()}。
 * 整个客户端只需要一个实例。
 */
public class AlContext implements SafeCloseable {

    private static final Logger LOG = Logger.getLogger(AlContext.class.getName());

    private long device;
    private long context;
    private ALCapabilities alCapabilities;
    private volatile boolean closed;

    private AlContext() {
    }

    /**
     * 创建并激活 OpenAL 上下文。
     *
     * @return 上下文实例
     * @throws IllegalStateException 无音频设备或 OpenAL 初始化失败
     */
    public static AlContext create() {
        AlContext ctx = new AlContext();
        ctx.init();
        return ctx;
    }

    private void init() {
        device = alcOpenDevice((ByteBuffer) null);  // null = 默认设备
        if (device == NULL) {
            throw new IllegalStateException("无法打开 OpenAL 设备（可能没有音频设备）");
        }

        ALCCapabilities alcCaps = ALC.createCapabilities(device);
        if (!alcCaps.OpenALC10) {
            alcCloseDevice(device);
            device = NULL;
            throw new IllegalStateException("OpenAL 设备不支持 ALC 1.0");
        }

        context = alcCreateContext(device, (IntBuffer) null);
        if (context == NULL) {
            alcCloseDevice(device);
            device = NULL;
            throw new IllegalStateException("无法创建 OpenAL 上下文");
        }

        if (!alcMakeContextCurrent(context)) {
            alcDestroyContext(context);
            alcCloseDevice(device);
            context = NULL;
            device = NULL;
            throw new IllegalStateException("无法激活 OpenAL 上下文");
        }

        alCapabilities = AL.createCapabilities(alcCaps);

        // 让 OpenAL 走线性距离衰减：距离 0 音量 1.0，达到 max distance 时 0。
        // 与 Attenuation.LINEAR 的数学一致，便于服务端下发的距离直接映射。
        // 注意：AL10 没有暴露 AL_LINEAR_DISTANCE 常量，但 alDistanceModel
        // 接受的是枚举值，0x0D02 即为 AL_LINEAR_DISTANCE。
        final int AL_LINEAR_DISTANCE = 0x0D02;
        AL10.alDistanceModel(AL_LINEAR_DISTANCE);

        int error = AL10.alGetError();
        if (error != AL10.AL_NO_ERROR) {
            LOG.log(Level.WARNING, "OpenAL 初始化后有错误码: {0}", error);
        }
    }

    /** 取 OpenAL 能力集，供 source / buffer 操作判断扩展支持。 */
    public ALCapabilities alcCapabilities() {
        return alCapabilities;
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            alcMakeContextCurrent(NULL);
            if (context != NULL) {
                alcDestroyContext(context);
            }
            if (device != NULL) {
                alcCloseDevice(device);
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "关闭 OpenAL 上下文失败", e);
        }
    }
}
