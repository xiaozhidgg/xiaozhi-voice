package com.xiaozhi.voice.neoforge;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** 与其他端一致的 VarInt 长度前缀语音载荷。 */
public record NeoVoicePayload(byte[] data) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<NeoVoicePayload> TYPE =
            new CustomPacketPayload.Type<>(
                    Identifier.fromNamespaceAndPath("xiaozhi-voice", "main"));

    private static final int MAX_BYTES = 64 * 1024;

    public static final StreamCodec<RegistryFriendlyByteBuf, NeoVoicePayload> CODEC =
            StreamCodec.of(NeoVoicePayload::write, NeoVoicePayload::read);

    private static void write(RegistryFriendlyByteBuf buf, NeoVoicePayload payload) {
        buf.writeVarInt(payload.data.length);
        buf.writeBytes(payload.data);
    }

    private static NeoVoicePayload read(RegistryFriendlyByteBuf buf) {
        int len = buf.readVarInt();
        if (len < 0 || len > MAX_BYTES) {
            throw new IllegalArgumentException("语音包长度非法: " + len);
        }
        byte[] data = new byte[len];
        buf.readBytes(data);
        return new NeoVoicePayload(data);
    }

    @Override
    public CustomPacketPayload.Type<NeoVoicePayload> type() {
        return TYPE;
    }
}
