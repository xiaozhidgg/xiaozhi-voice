package com.xiaozhi.voice.protocol.data;

import com.xiaozhi.voice.protocol.PacketBuffer;

/**
 * 配置快照：服务端下发给客户端的完整配置。
 *
 * <p>不可变。客户端收到后整体替换本地快照，不做增量合并——
 * 配置项只有十来个，全量传输比增量协议简单可靠得多。
 *
 * <p>注意：麦克风/扬声器音量**不在**这里。那是客户端本地设置，
 * 存在客户端自己的配置里，服务端不该管。
 */
public record ConfigSnapshot(
        int protocolVersion,
        int voicePort,
        String voiceHost,
        double maxVoiceDistance,
        double whisperDistance,
        double broadcastRange,
        String codec,
        int mtuSize,
        boolean enableGroups,
        boolean allowRecording,
        int keepAlive,
        boolean spectatorInteraction,
        boolean forceVoiceChat,
        boolean allowPings,
        String attenuationModel,
        String activationMode,
        boolean voiceAutoDetectOnFailure
) {
    public ConfigSnapshot(int protocolVersion,int voicePort,String voiceHost,double maxVoiceDistance,
                          double whisperDistance,double broadcastRange,String codec,int mtuSize,boolean enableGroups,
                          boolean allowRecording,int keepAlive,boolean spectatorInteraction,boolean forceVoiceChat,
                          boolean allowPings,String attenuationModel,String activationMode) {
        this(protocolVersion,voicePort,voiceHost,maxVoiceDistance,whisperDistance,broadcastRange,codec,mtuSize,
                enableGroups,allowRecording,keepAlive,spectatorInteraction,forceVoiceChat,allowPings,
                attenuationModel,activationMode,false);
    }

    /**
     * 序列化。
     *
     * <p>枚举用字符串而非序号：服务端将来加取值时，老客户端只是不认识，
     * 不会因为序号错位解析成别的值。
     */
    public void encode(PacketBuffer buf) {
        buf.writeVarInt(protocolVersion);
        buf.writeVarInt(voicePort);
        buf.writeString(voiceHost);
        buf.writeDouble(maxVoiceDistance);
        buf.writeDouble(whisperDistance);
        buf.writeDouble(broadcastRange);
        buf.writeString(codec);
        buf.writeVarInt(mtuSize);
        buf.writeBoolean(enableGroups);
        buf.writeBoolean(allowRecording);
        buf.writeVarInt(keepAlive);
        buf.writeBoolean(spectatorInteraction);
        buf.writeBoolean(forceVoiceChat);
        buf.writeBoolean(allowPings);
        // 新增字段一律加在末尾，保持与 decode 和 record 声明顺序一致
        buf.writeString(attenuationModel);
        buf.writeString(activationMode);
        if (voiceAutoDetectOnFailure) buf.writeBoolean(true);
    }

    public static ConfigSnapshot decode(PacketBuffer buf) {
        return new ConfigSnapshot(
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readString(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readString(),
                buf.readVarInt(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readVarInt(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readString(),
                buf.readString(),
                buf.readableBytes() > 0 && buf.readBoolean()
        );
    }

    /** 实际生效的广播范围：{@code broadcastRange < 0} 时跟随最大距离。 */
    public double effectiveBroadcastRange() {
        return effectiveBroadcastRange(maxVoiceDistance, broadcastRange);
    }

    public static double effectiveBroadcastRange(double maxVoiceDistance, double broadcastRange) {
        return broadcastRange < 0 ? maxVoiceDistance : Math.min(maxVoiceDistance, broadcastRange);
    }
}
