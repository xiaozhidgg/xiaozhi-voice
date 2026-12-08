package com.xiaozhi.voice.forge;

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
public record ForgeVoicePayload121(byte[] data) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<ForgeVoicePayload121> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath("xiaozhi-voice", "main"));

    private static final int MAX_BYTES = 64 * 1024;

    public static final StreamCodec<RegistryFriendlyByteBuf, ForgeVoicePayload121> CODEC =
            StreamCodec.of(ForgeVoicePayload121::write, ForgeVoicePayload121::read);

    private static void write(RegistryFriendlyByteBuf buf, ForgeVoicePayload121 payload) {
        buf.writeVarInt(payload.data.length);
        buf.writeBytes(payload.data);
    }

    private static ForgeVoicePayload121 read(RegistryFriendlyByteBuf buf) {
        int len = buf.readVarInt();
        if (len < 0 || len > MAX_BYTES) {
            throw new IllegalArgumentException("语音包长度非法: " + len);
        }
        byte[] data = new byte[len];
        buf.readBytes(data);
        return new ForgeVoicePayload121(data);
    }

    @Override
    public CustomPacketPayload.Type<ForgeVoicePayload121> type() {
        return TYPE;
    }
}
