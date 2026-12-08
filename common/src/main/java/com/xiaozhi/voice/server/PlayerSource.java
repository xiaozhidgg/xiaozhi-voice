package com.xiaozhi.voice.server;

import java.util.Collection;
import java.util.UUID;

/**
 * 在线玩家来源。
 *
 * <p>由各加载器实现（Fabric/NeoForge/Forge 的玩家列表 API 各不相同）。
 * 服务端逻辑通过这个接口取玩家，因此不依赖 Minecraft。
 */
public interface PlayerSource {

    /** 当前在线玩家。转发时遍历这个集合。 */
    Collection<PlayerView> onlinePlayers();

    /** 按 UUID 查玩家，不在线返回 null。 */
    PlayerView byId(UUID uuid);
}
