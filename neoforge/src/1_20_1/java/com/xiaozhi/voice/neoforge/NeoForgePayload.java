package com.xiaozhi.voice.neoforge;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * NeoForge 的语音载荷。
 *
 * <p>NeoForge 没有采用 MC 的 {@code CustomPacketPayload} 体系，而是用自己的
 * {@code SimpleChannel} + 手写 encoder/decoder。这里只是 {@code byte[]} 的包装，
 * 真正的协议编解码仍在 {@code McCodec}（平台无关）。
 *
 * <p>1.20.1 与 1.21.1 的 SimpleChannel API 一致，所以本类两版共用
 * （放在 {@code src/main}）。
 */
public class NeoForgePayload {

    /** 单包上限，防恶意长度。 */
    private static final int MAX_BYTES = 64 * 1024;

    private final byte[] data;

    public NeoForgePayload(byte[] data) {
        this.data = data;
    }

    public byte[] data() {
        return data;
    }

    public static void encode(NeoForgePayload payload, FriendlyByteBuf buf) {
        buf.writeVarInt(payload.data.length);
        buf.writeBytes(payload.data);
    }

    public static NeoForgePayload decode(FriendlyByteBuf buf) {
        int len = buf.readVarInt();
        if (len < 0 || len > MAX_BYTES) {
            throw new IllegalArgumentException("语音包长度非法: " + len);
        }
        byte[] data = new byte[len];
        buf.readBytes(data);
        return new NeoForgePayload(data);
    }

    /** 处理入口由 {@link NeoNetworking} 注入，避免本类依赖管理器。 */
    public void handleServer(Supplier<NetworkEvent.Context> ctxSupplier) {
        NeoNetworking.handleOnServer(data, ctxSupplier);
    }

    public void handleClient(Supplier<NetworkEvent.Context> ctxSupplier) {
        NeoNetworking.handleOnClient(data, ctxSupplier);
    }
}
