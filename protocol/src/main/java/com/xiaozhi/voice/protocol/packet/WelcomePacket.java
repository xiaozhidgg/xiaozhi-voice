package com.xiaozhi.voice.protocol.packet;

import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.PacketBuffer;

/**
 * 服务端 → 客户端：握手回应。
 *
 * <p>告诉客户端 UDP 语音服务的地址与端口，以及是否需要强制安装客户端 mod。
 * 客户端拿到后就开始连 UDP。
 */
public record WelcomePacket(
        int protocolVersion,
        /** UDP 语音端口。 */
        int voicePort,
        /** 语音主机地址，空串表示用 MC 连接的同一主机。 */
        String voiceHost,
        /** 服务端是否要求玩家必须装客户端 mod。 */
        boolean requireClientMod,
        /** 可选扩展：服务端支持 OP 配置界面。 */
        boolean adminConfigSupported,
        boolean groupInvitesSupported,
        boolean groupRangeSupported,
        boolean voiceLoopbackSupported
) implements McPacket {

    public WelcomePacket(int protocolVersion, int voicePort, String voiceHost, boolean requireClientMod) {
        this(protocolVersion, voicePort, voiceHost, requireClientMod, false, false, false, false);
    }

    public WelcomePacket(int protocolVersion, int voicePort, String voiceHost, boolean requireClientMod, boolean adminConfigSupported) {
        this(protocolVersion, voicePort, voiceHost, requireClientMod, adminConfigSupported, false, false, false);
    }

    public WelcomePacket(int protocolVersion, int voicePort, String voiceHost, boolean requireClientMod,
                         boolean adminConfigSupported, boolean groupInvitesSupported) {
        this(protocolVersion, voicePort, voiceHost, requireClientMod, adminConfigSupported, groupInvitesSupported, false, false);
    }

    public WelcomePacket(int protocolVersion, int voicePort, String voiceHost, boolean requireClientMod,
                         boolean adminConfigSupported, boolean groupInvitesSupported, boolean groupRangeSupported) {
        this(protocolVersion, voicePort, voiceHost, requireClientMod, adminConfigSupported, groupInvitesSupported, groupRangeSupported, false);
    }

    @Override
    public String id() {
        return ID_WELCOME;
    }

    // 注意：不要重写 protocolVersion()。
    // record 自动生成的 accessor 返回字段值（服务端实际版本），
    // 正是客户端做版本校验需要的。曾误写为返回 Protocol.VERSION（客户端常量），
    // 导致版本不兼容永远检测不出来。

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeVarInt(protocolVersion);
        buf.writeVarInt(voicePort);
        buf.writeString(voiceHost);
        buf.writeBoolean(requireClientMod);
        if (adminConfigSupported || groupInvitesSupported || groupRangeSupported || voiceLoopbackSupported) buf.writeBoolean(adminConfigSupported);
        if (groupInvitesSupported || groupRangeSupported || voiceLoopbackSupported) buf.writeBoolean(groupInvitesSupported);
        if (groupRangeSupported || voiceLoopbackSupported) buf.writeBoolean(groupRangeSupported);
        if (voiceLoopbackSupported) buf.writeBoolean(true);
    }

    public static WelcomePacket decode(PacketBuffer buf) {
        return new WelcomePacket(
                buf.readVarInt(), buf.readVarInt(), buf.readString(), buf.readBoolean(),
                buf.readableBytes() > 0 && buf.readBoolean(),
                buf.readableBytes() > 0 && buf.readBoolean(),
                buf.readableBytes() > 0 && buf.readBoolean(),
                buf.readableBytes() > 0 && buf.readBoolean());
    }
}
