package com.xiaozhi.voice.protocol;

/**
 * UDP 通道包（独立端口）。
 *
 * <p>这条通道承载实时音频。用数字 ID 而非字符串——每包省 10+ 字节，
 * 语音每秒 50 个包，累计可观。而且 UDP 包越小越不容易分片。
 *
 * <p>ID 分配：1~9 控制类，10+ 音频类。改动时保持向后兼容（不复用旧 ID）。
 */
public interface UdpPacket {

    /** 数字包 ID。 */
    int id();

    /** 序列化到缓冲（不含包 ID，ID 由外层框架写入）。 */
    void encode(PacketBuffer buf);

    // ── 包 ID 常量 ──────────────────────────────────────────

    int ID_AUTH = 1;
    int ID_AUTH_ACK = 2;
    int ID_KEEP_ALIVE = 3;
    int ID_MIC = 10;
    int ID_SOUND = 11;
    int ID_LOOPBACK = 12;
}
