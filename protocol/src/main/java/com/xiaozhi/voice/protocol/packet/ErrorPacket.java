package com.xiaozhi.voice.protocol.packet;

import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;

/**
 * 服务端 → 客户端：错误提示。
 *
 * <p>用于版本不兼容、认证失败、被服务端踢出语音等场景。
 * 明确告知原因，避免玩家面对"没声音"无从排查。
 */
public record ErrorPacket(
        ErrorCode code,
        String message
) implements McPacket {

    /** 错误码。 */
    public enum ErrorCode {
        /** 协议版本不兼容。 */
        VERSION_MISMATCH,
        /** UDP 认证失败。 */
        AUTH_FAILED,
        /** 服务端语音功能已关闭。 */
        VOICE_DISABLED,
        /** 玩家被管理员禁用语音。 */
        PLAYER_DISABLED,
        /** 服务端内部错误。 */
        INTERNAL,
        /** 其他。 */
        OTHER
    }

    public static ErrorPacket of(ErrorCode code, String message) {
        return new ErrorPacket(code, message);
    }

    public static ErrorPacket versionMismatch(int server, int client) {
        return new ErrorPacket(ErrorCode.VERSION_MISMATCH,
                "协议版本不兼容：服务端 " + server + "，客户端 " + client);
    }

    @Override
    public String id() {
        return ID_ERROR;
    }

    @Override
    public int protocolVersion() {
        return Protocol.VERSION;
    }

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeString(code.name());
        buf.writeString(message);
    }

    public static ErrorPacket decode(PacketBuffer buf) {
        ErrorCode code;
        try {
            code = ErrorCode.valueOf(buf.readString());
        } catch (IllegalArgumentException e) {
            code = ErrorCode.OTHER;
        }
        return new ErrorPacket(code, buf.readString());
    }
}
