package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.event.network.RegisterPayloadHandlersEvent;
import net.minecraftforge.network.handling.IPayloadContext;
import net.minecraftforge.network.registration.PayloadRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * NeoForge 1.21.1 网络层。
 *
 * <p>用 {@code RegisterPayloadHandlersEvent} 注册双向载荷。
 * 与 Fabric 的差异只在注册 API，载荷本身都是 MC 原生的
 * {@code CustomPacketPayload}。
 */
public final class ForgeNetworking121 {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    /** 协议版本标识，NeoForge 用它拒绝不兼容的客户端。 */
    private static final String NETWORK_VERSION = "1";

    private ForgeNetworking121() {
    }

    /** 注册双向载荷。 */
    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(NETWORK_VERSION);

        // 客户端 → 服务端：握手、状态上报、群组操作
        registrar.playToServer(ForgeVoicePayload121.TYPE, ForgeVoicePayload121.CODEC,
                ForgeNetworking121::handleOnServer);

        // 服务端 → 客户端：握手回应、密钥、配置、群组更新
        registrar.playToClient(ForgeVoicePayload121.TYPE, ForgeVoicePayload121.CODEC,
                ForgeNetworking121::handleOnClient);
    }

    private static void handleOnServer(ForgeVoicePayload121 payload, IPayloadContext context) {
        // enqueueWork 保证在主线程执行（会访问玩家位置等状态）
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            VoiceServerManager manager = ForgeVoice.serverManager();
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
                LOG.warn("处理语音包失败", e);
            }
        });
    }

    private static void handleOnClient(ForgeVoicePayload121 payload, IPayloadContext context) {
        context.enqueueWork(() -> ForgeClient121.accept(payload.data()));
    }

    // ── 发送 ────────────────────────────────────────────────

    public static void sendToPlayer(ServerPlayer player, McPacket packet) {
        if (player.connection == null) {
            return;
        }
        PacketDistributor.sendToPlayer(player,
                new ForgeVoicePayload121(McCodec.encode(packet)));
    }

    public static void sendToAll(Iterable<ServerPlayer> players, McPacket packet) {
        byte[] data = McCodec.encode(packet);
        ForgeVoicePayload121 payload = new ForgeVoicePayload121(data);
        for (ServerPlayer player : players) {
            if (player.connection != null) {
                PacketDistributor.sendToPlayer(player, payload);
            }
        }
    }

    /** 客户端发给服务端。 */
    public static void sendToServer(McPacket packet) {
        PacketDistributor.sendToServer(new ForgeVoicePayload121(McCodec.encode(packet)));
    }
}
