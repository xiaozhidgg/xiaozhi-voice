package com.xiaozhi.voice.protocol;

/**
 * Minecraft 通道包（TCP，走 MC 自带连接）。
 *
 * <p>这条通道承载：握手、认证密钥、配置同步、群组管理、玩家状态。
 * 特点是可靠有序、受 MC 协议保护，但不适合传实时音频（TCP 重传会累积延迟）。
 *
 * <p>包 ID 用字符串而非数字，因为 MC 的自定义包注册用 {@code ResourceLocation}。
 */
public interface McPacket {

    /** 包 ID，对应 {@code xiaozhi-voice:<id>} 的资源路径部分。 */
    String id();

    /** 序列化到缓冲。 */
    void encode(PacketBuffer buf);

    /** 协议层版本，用于握手协商。 */
    int protocolVersion();

    // ── 包 ID 常量（集中管理，避免拼写错误） ──────────────

    String ID_HELLO = "hello";
    String ID_WELCOME = "welcome";
    String ID_CONFIG = "config";
    String ID_SECRET = "secret";
    String ID_PLAYER_STATE = "player_state";
    String ID_GROUP = "group";
    String ID_ERROR = "error";
}
