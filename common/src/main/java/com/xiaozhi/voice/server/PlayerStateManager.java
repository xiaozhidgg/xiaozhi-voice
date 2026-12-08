package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.data.PlayerVoiceState;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 玩家语音状态管理。
 *
 * <p>保存每位玩家的静音/禁用/耳语/群组状态。状态变更由客户端上报，
 * 服务端转发音频时查询（不缓存到会话里，保证改完立即生效）。
 */
public class PlayerStateManager {

    private final Map<UUID, PlayerVoiceState> states = new ConcurrentHashMap<>();

    /** 玩家进服时初始化。 */
    public void register(UUID playerId) {
        states.putIfAbsent(playerId, PlayerVoiceState.DEFAULT);
    }

    /** 玩家离开时清理。 */
    public void unregister(UUID playerId) {
        states.remove(playerId);
    }

    /** 取状态，未登记返回默认值（不写回，避免为离线玩家占内存）。 */
    public PlayerVoiceState get(UUID playerId) {
        return states.getOrDefault(playerId, PlayerVoiceState.DEFAULT);
    }

    /** 服务端内部替换完整状态。 */
    public void set(UUID playerId, PlayerVoiceState state) {
        states.put(playerId, state);
    }

    /** 客户端可上报自己的静音和耳语；禁用与群组归属由服务端管理。 */
    public void applyClientReport(UUID playerId, PlayerVoiceState report) {
        states.computeIfPresent(playerId, (id, current) -> new PlayerVoiceState(
                report.muted(), current.disabled(), report.whispering(), current.groupId()));
    }

    /** 切换静音（自己听不到自己说话，但别人仍能听到——除非被管理员禁用）。 */
    public void setMuted(UUID playerId, boolean muted) {
        PlayerVoiceState s = get(playerId);
        set(playerId, new PlayerVoiceState(muted, s.disabled(), s.whispering(), s.groupId()));
    }

    /** 管理员禁用某玩家语音。 */
    public void setDisabled(UUID playerId, boolean disabled) {
        PlayerVoiceState s = get(playerId);
        set(playerId, new PlayerVoiceState(s.muted(), disabled, s.whispering(), s.groupId()));
    }

    /** 切换耳语模式。 */
    public void setWhispering(UUID playerId, boolean whispering) {
        PlayerVoiceState s = get(playerId);
        set(playerId, new PlayerVoiceState(s.muted(), s.disabled(), whispering, s.groupId()));
    }

    /** 设置所在群组，{@code null} 表示离开群组。 */
    public void setGroup(UUID playerId, String groupId) {
        PlayerVoiceState s = get(playerId);
        set(playerId, new PlayerVoiceState(s.muted(), s.disabled(), s.whispering(), groupId));
    }

    /** 在线状态快照（只读，用于广播）。 */
    public Map<UUID, PlayerVoiceState> snapshot() {
        return Map.copyOf(states);
    }

    public int size() {
        return states.size();
    }
}
