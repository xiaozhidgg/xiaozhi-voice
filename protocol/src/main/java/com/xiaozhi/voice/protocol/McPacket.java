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

    /**
     * 该包所属的协议版本。
     *
     * <p>默认返回本端实现的 {@link Protocol#VERSION}，表示"我这个包是按哪个版本写的"。
     *
     * <p><b>例外</b>：{@code WelcomePacket} 等携带对端版本的包，
     * 其 record 字段会自动生成同名 accessor 返回**对端**的版本。
     * 那种情况下不要再手动重写，否则会把对端版本盖成自己的常量。
     */
    int protocolVersion();

    // ── 包 ID 常量（集中管理，避免拼写错误） ──────────────

    String ID_HELLO = "hello";
    String ID_WELCOME = "welcome";
    String ID_CONFIG = "config";
    String ID_ADMIN_CONFIG = "admin_config";
    String ID_SECRET = "secret";
    String ID_PLAYER_STATE = "player_state";
    String ID_GROUP = "group";
    String ID_GROUP_RANGE = "group_range";
    String ID_ERROR = "error";
}
