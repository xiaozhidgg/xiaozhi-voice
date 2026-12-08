package com.xiaozhi.voice.fabric;

import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Consumer;

/**
 * Fabric 1.20.1 网络层。
 *
 * <p>与 1.21.1 的差异：1.20.1 用 {@code Identifier} + {@code PacketByteBuf} 的旧 API，
 * 1.20.5 之后换成了 {@code CustomPayload} + {@code StreamCodec}。
 * 载荷内容本身相同（都是 {@code McCodec} 编码的字节），只是搬运方式不同。
 */
public final class FabricNetworking {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    /** 通道 ID。 */
    public static final ResourceLocation CHANNEL =
            new ResourceLocation("xiaozhi-voice", "main");

    private static final int MAX_BYTES = 64 * 1024;

    private FabricNetworking() {
    }

    /** 服务端注册接收器。 */
    public static void registerServer(VoiceServerManager manager) {
        ServerPlayNetworking.registerGlobalReceiver(CHANNEL,
                (server, player, handler, buf, responseSender) -> {
                    byte[] data = readSafely(buf);
                    if (data == null) {
                        return;
                    }
                    // 网络回调不在主线程，切回去（会访问玩家位置等状态）
                    server.execute(() -> {
                        try {
                            manager.handlePacket(player, McCodec.decode(data));
                        } catch (ProtocolException e) {
                            LOG.debug("收到非法语音包（来自 {}）: {}",
                                    player.getName().getString(), e.getMessage());
                        } catch (RuntimeException e) {
                            LOG.warn("处理语音包失败", e);
                        }
                    });
                });

        LOG.info("Fabric 语音通道已注册（1.20.1）");
    }

    /** 客户端注册接收器。 */
    public static void registerClient(Consumer<byte[]> onPayload) {
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
                .registerGlobalReceiver(CHANNEL, (client, handler, buf, responseSender) -> {
                    byte[] data = readSafely(buf);
                    if (data == null) {
                        return;
                    }
                    client.execute(() -> onPayload.accept(data));
                });
    }

    /**
     * 安全读取载荷。
     *
     * <p>限制长度：恶意客户端可以声称超大长度，{@code readByteArray} 会直接分配，
     * 造成内存压力。
     */
    private static byte[] readSafely(FriendlyByteBuf buf) {
        try {
            int len = buf.readVarInt();
            if (len < 0 || len > MAX_BYTES) {
                LOG.debug("语音包长度非法: {}", len);
                return null;
            }
            byte[] data = new byte[len];
            buf.readBytes(data);
            return data;
        } catch (RuntimeException e) {
            // 数据不完整，丢弃
            return null;
        }
    }

    /** 发给单个玩家。 */
    public static void sendToPlayer(ServerPlayer player, McPacket packet) {
        if (!ServerPlayNetworking.canSend(player, CHANNEL)) {
            return;  // 客户端没装 mod
        }
        byte[] data = McCodec.encode(packet);
        FriendlyByteBuf buf = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
        buf.writeVarInt(data.length);
        buf.writeBytes(data);
        ServerPlayNetworking.send(player, CHANNEL, buf);
    }

    /** 发给多个玩家。 */
    public static void sendToAll(Iterable<ServerPlayer> players, McPacket packet) {
        for (ServerPlayer player : players) {
            sendToPlayer(player, packet);
        }
    }

    /** 客户端发包（1.20.1 的客户端没有 canSend 检查）。 */
    public static void sendToServer(McPacket packet) {
        byte[] data = McCodec.encode(packet);
        FriendlyByteBuf buf = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
        buf.writeVarInt(data.length);
        buf.writeBytes(data);
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
                .send(CHANNEL, buf);
    }

    /** 客户端能否发送（判断服务端是否装了 mod）。 */
    public static boolean canSendToServer() {
        return net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
                .getSendable(CHANNEL);
    }
}
