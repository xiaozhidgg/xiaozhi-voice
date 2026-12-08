package com.xiaozhi.voice.neoforge;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * NeoForge 1.21.1 的语音载荷。
 *
 * <p>与 Fabric 1.21.1 的实现逻辑相同（都是 MC 原生的 {@link CustomPacketPayload}），
 * 只是注册方式不同：NeoForge 用 {@code RegisterPayloadHandlersEvent}，
 * Fabric 用 {@code PayloadTypeRegistry}。
 */
public record NeoVoicePayload(byte[] data) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<NeoVoicePayload> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath("xiaozhi-voice", "main"));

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
