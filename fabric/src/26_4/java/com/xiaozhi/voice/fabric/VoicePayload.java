package com.xiaozhi.voice.fabric;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** 仅封装 McCodec 的原始字节，三个加载器共用同一协议。 */
public record VoicePayload(byte[] data) implements CustomPacketPayload {

    /** 通道 ID：{@code xiaozhi-voice:main}。 */
    public static final CustomPacketPayload.Type<VoicePayload> TYPE =
            new CustomPacketPayload.Type<>(
                    Identifier.fromNamespaceAndPath("xiaozhi-voice", "main"));

    /**
     * 单包上限。
     *
     * <p>协议包都很小（配置快照约 100 字节，群组列表最多几 KB），
     * 设 64KB 上限防止恶意客户端发超大数据导致内存分配。
     */
    private static final int MAX_BYTES = 64 * 1024;

    /** 流编解码器。 */
    public static final StreamCodec<RegistryFriendlyByteBuf, VoicePayload> CODEC =
            StreamCodec.of(VoicePayload::write, VoicePayload::read);

    private static void write(RegistryFriendlyByteBuf buf, VoicePayload payload) {
        buf.writeVarInt(payload.data.length);
        buf.writeBytes(payload.data);
    }

    private static VoicePayload read(RegistryFriendlyByteBuf buf) {
        int len = buf.readVarInt();
        if (len < 0 || len > MAX_BYTES) {
            // 抛异常会被 MC 的网络层捕获并断开该客户端，符合预期
            throw new IllegalArgumentException("语音包长度非法: " + len);
        }
        byte[] data = new byte[len];
        buf.readBytes(data);
        return new VoicePayload(data);
    }

    @Override
    public CustomPacketPayload.Type<VoicePayload> type() {
        return TYPE;
    }
}
