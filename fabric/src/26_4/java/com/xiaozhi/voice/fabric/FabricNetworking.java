package com.xiaozhi.voice.fabric;

import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Function;

/**
 * Fabric 26.4 网络层。
 *
 * <p>只做三件事：注册载荷类型、收包转给 {@link VoiceServerManager}、发包。
 * 协议编解码在 protocol 模块，玩家/配置逻辑在 common 与 common-mc，
 * 这里保持极薄。
 */
public final class FabricNetworking {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    private FabricNetworking() {
    }

    /** 在公共入口注册一次：客户端注册接收器前，双向载荷类型必须已就绪。 */
    public static void register(Function<MinecraftServer, VoiceServerManager> managerForServer) {
        PayloadTypeRegistry.serverboundPlay().register(VoicePayload.TYPE, VoicePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(VoicePayload.TYPE, VoicePayload.CODEC);

        ServerPlayNetworking.registerGlobalReceiver(VoicePayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            // 网络回调不一定在主线程，切回主线程再处理（会访问玩家位置等状态）
            context.server().execute(() -> {
                // 全局接收器跨存档复用；在服务端线程取当前实例，避免持有已关闭世界的管理器。
                VoiceServerManager manager = managerForServer.apply(context.server());
                if (manager == null) {
                    return;
                }
                try {
                    McPacket packet = McCodec.decode(payload.data());
                    manager.handlePacket(player, packet);
                } catch (ProtocolException e) {
                    LOG.debug("收到非法语音包（来自 {}）: {}",
                            player.getName().getString(), e.getMessage());
                } catch (RuntimeException e) {
                    LOG.warn("处理语音包失败（来自 {}）", player.getName().getString(), e);
                }
            });
        });

        LOG.info("Fabric 语音通道已注册");
    }

    /** 发给单个玩家。 */
    public static void sendToPlayer(ServerPlayer player, McPacket packet) {
        if (!ServerPlayNetworking.canSend(player, VoicePayload.TYPE)) {
            // 客户端没装 mod，静默跳过
            return;
        }
        ServerPlayNetworking.send(player, new VoicePayload(McCodec.encode(packet)));
    }

    /** 发给所有能接收的玩家。 */
    public static void sendToAll(Iterable<ServerPlayer> players, McPacket packet) {
        byte[] bytes = McCodec.encode(packet);
        for (ServerPlayer player : players) {
            if (ServerPlayNetworking.canSend(player, VoicePayload.TYPE)) {
                ServerPlayNetworking.send(player, new VoicePayload(bytes));
            }
        }
    }
}
