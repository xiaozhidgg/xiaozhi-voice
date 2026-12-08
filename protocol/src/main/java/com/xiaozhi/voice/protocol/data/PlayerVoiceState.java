package com.xiaozhi.voice.protocol.data;

/**
 * 玩家的语音状态。
 *
 * <p>由客户端上报、服务端广播。服务端转发音频时据此过滤：
 * 静音/禁用/不在同一群组的人收不到。
 */
public record PlayerVoiceState(
        boolean muted,
        boolean disabled,
        boolean whispering,
        /** 所在群组 ID，null 表示不在任何群组。 */
        String groupId
) {

    public static final PlayerVoiceState DEFAULT =
            new PlayerVoiceState(false, false, false, null);

    public void encode(com.xiaozhi.voice.protocol.PacketBuffer buf) {
        buf.writeBoolean(muted);
        buf.writeBoolean(disabled);
        buf.writeBoolean(whispering);
        buf.writeString(groupId);
    }

    public static PlayerVoiceState decode(com.xiaozhi.voice.protocol.PacketBuffer buf) {
        boolean muted = buf.readBoolean();
        boolean disabled = buf.readBoolean();
        boolean whispering = buf.readBoolean();
        String group = buf.readString();
        return new PlayerVoiceState(muted, disabled, whispering, group.isEmpty() ? null : group);
    }

    /** 能否说话（未被静音也未禁用）。 */
    public boolean canSpeak() {
        return !muted && !disabled;
    }
}
