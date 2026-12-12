package com.xiaozhi.voice.audio.spatial;

import com.xiaozhi.voice.audio.api.SafeCloseable;
import org.lwjgl.openal.AL10;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToDoubleFunction;

/**
 * 3D 空间音频引擎。
 *
 * <p>职责：
 * <ul>
 *   <li>管理所有说话者的声源（每个 UUID 一个 {@link SpatialSource}）</li>
 *   <li>同步监听者（本地玩家相机）的位置与朝向</li>
 *   <li>清理长期无数据的声源，避免占满 OpenAL 的 source 上限</li>
 * </ul>
 *
 * <p>线程模型：所有 OpenAL 调用必须在同一线程。本类内部不做线程切换，
 * 调用方需保证在客户端主线程或单独的音频线程调用。
 */
public class SpatialAudioEngine implements SafeCloseable {

    /** 声源静默超过此毫秒数即回收。 */
    private static final long IDLE_TIMEOUT_MS = 5_000L;

    /** OpenAL 默认实现通常支持 256 个 source，留余量。 */
    private static final int MAX_SOURCES = 128;

    private final AlContext context;
    private final Map<UUID, SpatialSource> sources = new ConcurrentHashMap<>();

    /**
     * 每个声源的位置与最大距离，用于每帧重算增益。
     *
     * <p>为什么单独存一份：SpatialSource 只管 OpenAL 句柄，
     * 不想让它依赖 McVec 之类的东西；而且算增益是引擎的职责。
     */
    private final Map<UUID, SourceState> sourceStates = new ConcurrentHashMap<>();

    /** 声源位置 + 服务端给的可听距离。 */
    private record SourceState(Vec3 position, float maxDistance, boolean group) {
    }

    /** 衰减模型。可热切换（服务端配置变更时）。 */
    private volatile Attenuation attenuation;
    private ToDoubleFunction<UUID> playerGain = id -> 1.0;

    /** 监听者（相机）位置，用于算距离。 */
    private volatile Vec3 listenerPosition;

    private volatile boolean closed;
    private long lastCleanup;

    public SpatialAudioEngine(AlContext context, Attenuation attenuation) {
        this.context = context;
        this.attenuation = attenuation;
    }

    public static SpatialAudioEngine create(Attenuation attenuation) {
        return create(attenuation, "");
    }

    public static SpatialAudioEngine create(Attenuation attenuation, String device) {
        return new SpatialAudioEngine(AlContext.create(device), attenuation);
    }

    /**
     * 更新监听者（本地玩家）位置与朝向。
     *
     * @param position 相机位置
     * @param forward  朝向向量（已归一化）
     * @param up       上方向量（通常 0,1,0）
     */
    public void updateListener(Vec3 position, Vec3 forward, Vec3 up) {
        if (closed) {
            return;
        }
        this.listenerPosition = position;
        try (var ignored = context.bind()) {
            AL10.alListener3f(AL10.AL_POSITION, (float) position.x(), (float) position.y(), (float) position.z());
            float[] orientation = {(float) forward.x(), (float) forward.y(), (float) forward.z(),
                    (float) up.x(), (float) up.y(), (float) up.z()};
            AL10.alListenerfv(AL10.AL_ORIENTATION, orientation);
        }
    }

    /**
     * 播放一位说话者的音频。
     *
     * @param speakerId  说话者 UUID
     * @param position   说话者位置
     * @param pcm        已解码的 PCM（16-bit LE 立体声）
     * @param maxDistance 服务端下发的可听距离
     */
    public boolean play(UUID speakerId, Vec3 position, byte[] pcm, float maxDistance) {
        if (closed || pcm == null || pcm.length == 0) {
            return false;
        }
        try (var ignored = context.bind()) {
            return playBound(speakerId, position, pcm, maxDistance, false);
        }
    }

    public boolean playGroup(UUID speakerId, Vec3 position, byte[] pcm) {
        if (closed || pcm == null || pcm.length == 0) return false;
        try (var ignored = context.bind()) { return playBound(speakerId, position, pcm, 1F, true); }
    }

    private boolean playBound(UUID speakerId, Vec3 position, byte[] pcm, float maxDistance, boolean group) {
        SpatialSource source = sources.get(speakerId);
        if (source == null) {
            if (sources.size() >= MAX_SOURCES) {
                // 声源已满，先清理空闲的
                cleanup(true);
                if (sources.size() >= MAX_SOURCES) {
                    return false;  // 仍然满，丢弃本次音频
                }
            }
            source = new SpatialSource();
            sources.put(speakerId, source);
        }
        source.setGroup(group);
        source.setPosition(position.x(), position.y(), position.z());
        source.setMaxDistance(maxDistance);
        sourceStates.put(speakerId, new SourceState(position, maxDistance, group));
        // 立刻按当前距离设一次增益，避免第一帧以全音量播出去再突然变小
        applyGain(speakerId, source);
        return source.queuePcm(pcm);
    }

    /** 玩家离开或停止说话时清除其声源。 */
    public void remove(UUID speakerId) {
        sourceStates.remove(speakerId);
        SpatialSource source = sources.remove(speakerId);
        if (source != null) {
            try (var ignored = context.bind()) { source.close(); }
        }
    }

    /**
     * 定期清理空闲声源。
     *
     * <p>由客户端主循环每 tick 调用一次即可（内部有限流）。
     */
    public void tick() {
        if (closed) {
            return;
        }
        // 增益每帧更新：玩家在移动，距离一直在变。
        // 这一步不能像清理那样限流，否则音量会一跳一跳的。
        if (sources.isEmpty()) return;
        try (var ignored = context.bind()) {
            updateGains();
            long playbackNow = System.nanoTime();
            sources.values().forEach(source -> source.servicePlayback(playbackNow));
            long now = System.currentTimeMillis();
            if (now - lastCleanup >= 1_000L) {
                lastCleanup = now;
                cleanup(false);
            }
        }
    }

    /** 按当前监听者位置重算单个声源的增益。 */
    private void applyGain(UUID speakerId, SpatialSource source) {
        SourceState state = sourceStates.get(speakerId);
        if (state != null) source.setGain(state.group() ? groupGain(speakerId) : effectiveGain(speakerId, state.position(), state.maxDistance()));
    }

    public float effectiveGain(UUID speakerId, Vec3 position, float maxDistance) {
        Vec3 listener = listenerPosition;
        float spatial = listener == null ? 1F : attenuation.gain((float) listener.distanceTo(position), maxDistance);
        return Math.max(0F, Math.min(2.25F, spatial * (float) playerGain.applyAsDouble(speakerId)));
    }

    public float groupGain(UUID speakerId) {
        return Math.max(0F, Math.min(2.25F, (float) playerGain.applyAsDouble(speakerId)));
    }

    public void setPlayerGain(ToDoubleFunction<UUID> gain) {
        playerGain = gain;
        if (!closed && !sources.isEmpty()) try (var ignored = context.bind()) { updateGains(); }
    }

    /** Native test and diagnostics can inspect voice sources without touching the game context. */
    public AlContext.Scope bindForInspection() { return context.bind(); }

    /** 重算所有声源的增益。 */
    private void updateGains() {
        sources.forEach((id, source) -> applyGain(id, source));
    }

    private void cleanup(boolean aggressive) {
        List<UUID> toRemove = new ArrayList<>();
        sources.forEach((id, source) -> {
            boolean idle = aggressive
                    ? !source.isPlaying()
                    : source.isIdle(IDLE_TIMEOUT_MS);
            if (idle) {
                toRemove.add(id);
            }
        });
        for (UUID id : toRemove) {
            remove(id);
        }
    }

    public void clearSources() {
        if (!closed && !sources.isEmpty()) try (var ignored = context.bind()) {
            sources.values().forEach(SpatialSource::close);
            sources.clear();
            sourceStates.clear();
        }
    }

    /** 当前活跃声源数。 */
    public int activeSourceCount() {
        return sources.size();
    }

    public Attenuation attenuation() {
        return attenuation;
    }

    /**
     * 切换衰减模型。
     *
     * <p>下一帧 {@link #tick()} 就会用新模型重算所有声源增益，
     * 不需要重连或重启。
     */
    public void setAttenuation(Attenuation model) {
        if (model != null) {
            this.attenuation = model;
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try (var ignored = context.bind()) {
            sources.values().forEach(SpatialSource::close);
            sources.clear();
            sourceStates.clear();
        } finally {
            context.close();
        }
    }
}
