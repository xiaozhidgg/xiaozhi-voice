package com.xiaozhi.voice.fabric;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 语音通道的自定义载荷。
 *
 * <p>Fabric 在 MC 1.20.5 之后重写了整个网络 API（旧的
 * {@code PacketByteBuf} + {@code registerGlobalReceiver(Identifier, ...)}
 * 已移除），这里用新的 {@link CustomPacketPayload} 体系。
 *
 * <p>载荷内容就是 {@code McCodec} 编码后的字节——协议编解码保持在
 * 平台无关的 protocol 模块里，平台层只负责搬运字节，这样三个加载器
 * 的协议完全一致。
 */
public record VoicePayload(byte[] data) implements CustomPacketPayload {

    /** 通道 ID：{@code xiaozhi-voice:main}。 */
    public static final CustomPacketPayload.Type<VoicePayload> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath("xiaozhi-voice", "main"));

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
