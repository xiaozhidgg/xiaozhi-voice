package com.xiaozhi.voice.server;

import com.xiaozhi.voice.audio.spatial.Vec3;

import java.util.UUID;

/**
 * 服务端眼中的一名玩家。
 *
 * <p>这个接口是本项目**不依赖 Minecraft** 的关键：
 * 服务端的转发逻辑只需要知道「谁、在哪、是不是观战」，
 * 不需要认识 {@code ServerPlayer}。各加载器提供实现，服务端核心逻辑
 * 因此可以在纯 Java 环境下单元测试。
 *
 * <p>实现必须是线程安全的——服务端转发线程会并发读取这些方法。
 */
public interface PlayerView {

    UUID uuid();

    /** 玩家当前坐标。跨维度时加载器应返回 {@code null} 表示不可达。 */
    Vec3 position();

    /** 是否处于观战模式。 */
    boolean isSpectator();

    /** 是否仍在线（可能已断开但尚未清理）。 */
    boolean isOnline();

    /**
     * 所在维度标识。
     *
     * <p>不同维度的玩家距离没有意义——主世界和下界的 x=0 不是同一个地方。
     * 返回相同值才参与距离计算。
     */
    String dimension();

    /**
     * 玩家显示名。
     *
     * <p>给 default 实现是为了不破坏已有的测试替身——它们只关心
     * 位置和维度，不关心名字。客户端 HUD 需要真名，会覆盖它。
     */
    default String name() {
        String id = uuid().toString();
        return id.substring(0, Math.min(8, id.length()));
    }
}
