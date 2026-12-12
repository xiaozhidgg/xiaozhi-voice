package com.xiaozhi.voice.neoforge;

import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.DirectionalPayloadHandler;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * NeoForge 1.21.1 网络层。
 *
 * <p>用 {@code RegisterPayloadHandlersEvent} 注册双向载荷。
 * 与 Fabric 的差异只在注册 API，载荷本身都是 MC 原生的
 * {@code CustomPacketPayload}。
 */
public final class NeoNetworking {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    /** 协议版本标识，NeoForge 用它拒绝不兼容的客户端。 */
    private static final String NETWORK_VERSION = "1";

    private NeoNetworking() {
    }

    /** 注册双向载荷。 */
    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        // 同一个载荷 ID 在 PLAY 阶段只能注册一次。是否强制安装由登录后的 Hello 策略决定。
        PayloadRegistrar registrar = event.registrar(NETWORK_VERSION).optional();
        registrar.playBidirectional(NeoVoicePayload.TYPE, NeoVoicePayload.CODEC,
                new DirectionalPayloadHandler<>(NeoNetworking::handleOnClient, NeoNetworking::handleOnServer));
    }

    private static void handleOnServer(NeoVoicePayload payload, IPayloadContext context) {
        // enqueueWork 保证在主线程执行（会访问玩家位置等状态）
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            VoiceServerManager manager = NeoForgeVoice.serverManager();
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

    private static void handleOnClient(NeoVoicePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> NeoForgeClient.accept(payload.data()));
    }

    // ── 发送 ────────────────────────────────────────────────

    public static void sendToPlayer(ServerPlayer player, McPacket packet) {
        if (player.connection == null || !player.connection.hasChannel(NeoVoicePayload.TYPE)) {
            return;
        }
        PacketDistributor.sendToPlayer(player,
                new NeoVoicePayload(McCodec.encode(packet)));
    }

    public static void sendToAll(Iterable<ServerPlayer> players, McPacket packet) {
        byte[] data = McCodec.encode(packet);
        NeoVoicePayload payload = new NeoVoicePayload(data);
        for (ServerPlayer player : players) {
            if (player.connection != null && player.connection.hasChannel(NeoVoicePayload.TYPE)) {
                PacketDistributor.sendToPlayer(player, payload);
            }
        }
    }

    /** 客户端发给服务端。 */
    public static void sendToServer(McPacket packet) {
        PacketDistributor.sendToServer(new NeoVoicePayload(McCodec.encode(packet)));
    }
}
