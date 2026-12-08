package com.xiaozhi.voice.forge;

import net.minecraft.network.FriendlyByteBuf;

/**
 * Forge 1.21.1 的语音载荷。
 *
 * <p>Forge 1.21.1 仍提供 {@code SimpleChannel}，但改用
 * {@code ChannelBuilder} 构建，且 handler 的上下文类型从
 * {@code NetworkEvent.Context} 换成了 {@code CustomPayloadEvent.Context}。
 *
 * <p>只提供手写 encoder/decoder——{@code messageBuilder} 链式 API
 * 直接接收这两个函数引用，不需要再包一层 {@code StreamCodec}。
 */
public class ForgeVoicePayload121 {

    private static final int MAX_BYTES = 64 * 1024;

    private final byte[] data;

    public ForgeVoicePayload121(byte[] data) {
        this.data = data;
    }

    public byte[] data() {
        return data;
    }

    public static void encode(ForgeVoicePayload121 payload, FriendlyByteBuf buf) {
        buf.writeVarInt(payload.data.length);
        buf.writeBytes(payload.data);
    }

    public static ForgeVoicePayload121 decode(FriendlyByteBuf buf) {
        int len = buf.readVarInt();
        if (len < 0 || len > MAX_BYTES) {
            throw new IllegalArgumentException("语音包长度非法: " + len);
        }
        byte[] data = new byte[len];
        buf.readBytes(data);
        return new ForgeVoicePayload121(data);
    }
}
