package com.xiaozhi.voice.audio.spatial;

import com.xiaozhi.voice.audio.api.SafeCloseable;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.ALCCapabilities;
import org.lwjgl.openal.ALCapabilities;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import static org.lwjgl.openal.ALC10.*;
import static org.lwjgl.openal.EXTThreadLocalContext.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/** Voice OpenAL context. Never replaces Minecraft's process-wide sound context. */
public final class AlContext implements SafeCloseable {
    private long device;
    private long context;
    private ALCCapabilities alcCapabilities;
    private ALCapabilities alCapabilities;
    private boolean closed;

    private AlContext() { }

    public static AlContext create() { return create(""); }

    public static AlContext create(String name) {
        AlContext ctx = new AlContext();
        try { ctx.init(name); return ctx; }
        catch (RuntimeException | Error e) { ctx.close(); throw e; }
    }

    public static java.util.List<String> outputDevices() {
        var caps = ALC.getCapabilities();
        int kind = caps.ALC_ENUMERATE_ALL_EXT ? org.lwjgl.openal.EnumerateAllExt.ALC_ALL_DEVICES_SPECIFIER : ALC_DEVICE_SPECIFIER;
        if (!caps.ALC_ENUMERATE_ALL_EXT && !caps.ALC_ENUMERATION_EXT) return java.util.List.of();
        var devices = org.lwjgl.openal.ALUtil.getStringList(NULL, kind);
        return devices == null ? java.util.List.of() : devices.stream().distinct().toList();
    }

    private void init(String name) {
        device = name.isEmpty() ? alcOpenDevice((ByteBuffer) null) : alcOpenDevice(name);
        if (device == NULL) throw new IllegalStateException("无法打开语音 OpenAL 设备");
        ALCCapabilities previous = ALC.getCapabilities();
        try {
            alcCapabilities = ALC.createCapabilities(device);
            if (!alcCapabilities.OpenALC10 || !alcCapabilities.ALC_EXT_thread_local_context) {
                throw new IllegalStateException("OpenAL 不支持独立线程上下文");
            }
            context = alcCreateContext(device, (IntBuffer) null);
            if (context == NULL) throw new IllegalStateException("无法创建语音 OpenAL 上下文");
            try (Scope ignored = bind()) {
                alCapabilities = AL.createCapabilities(alcCapabilities);
                AL10.alDistanceModel(AL10.AL_NONE);
                int error = AL10.alGetError();
                if (error != AL10.AL_NO_ERROR) throw new IllegalStateException("语音 OpenAL 初始化错误: " + error);
            }
        } finally {
            ALC.setCapabilities(previous);
        }
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable { @Override void close(); }
    private static final Scope ALREADY_BOUND = () -> {};

    /** Binds only the current thread and restores its previous state when voice work ends. */
    public Scope bind() {
        if (closed || context == NULL) throw new IllegalStateException("语音 OpenAL 上下文未就绪");
        long previous = alcGetThreadContext();
        if (previous == context) return ALREADY_BOUND;
        ALCapabilities previousCaps = previous == NULL ? null : AL.getCapabilities();
        ALCCapabilities previousDeviceCaps = ALC.getCapabilities();
        if (!alcSetThreadContext(context)) throw new IllegalStateException("无法切换语音 OpenAL 上下文");
        ALC.setCapabilities(alcCapabilities);
        AL.setCurrentThread(alCapabilities);
        return () -> {
            try {
                if (!alcSetThreadContext(previous)) throw new IllegalStateException("无法恢复原 OpenAL 上下文");
            } finally {
                AL.setCurrentThread(previousCaps);
                ALC.setCapabilities(previousDeviceCaps);
            }
        };
    }

    public ALCCapabilities alcCapabilities() { return alcCapabilities; }
    public boolean isClosed() { return closed; }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { if (context != NULL) alcDestroyContext(context); }
        finally { if (device != NULL) alcCloseDevice(device); }
    }
}
