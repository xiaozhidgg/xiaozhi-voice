package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Supplier;

/**
 * Forge 网络层（SimpleChannel）。
 *
 * <p>Forge 一直用自己的 {@code SimpleChannel}，未跟进 MC 原生的
 * {@code CustomPacketPayload}。1.20.1 与 1.21.1 的这一套 API 相同，
 * 所以本类两版共用。
 *
 * <p>与 Fabric/NeoForge 的差异只在注册方式，载荷内容一致
 * （都是 {@code McCodec} 编码的字节）。
 */
public final class ForgeNetworking {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    private static final String PROTOCOL = "1";

    public static final SimpleChannel CHANNEL = NetworkRegistry.ChannelBuilder
            .named(new ResourceLocation("xiaozhi-voice", "main"))
            .networkProtocolVersion(() -> PROTOCOL)
            .clientAcceptedVersions(NetworkRegistry.acceptMissingOr(PROTOCOL))
            .serverAcceptedVersions(NetworkRegistry.acceptMissingOr(PROTOCOL))
            .simpleChannel();

    /** 服务端管理器，由 {@link ForgeServer} 注入。 */
    private static VoiceServerManager manager;

    private ForgeNetworking() {
    }

    // SimpleChannel 依据运行时类型选择发送编号，两个方向必须使用不同的类。
    private static final class Serverbound extends ForgeVoicePayload {
        Serverbound(byte[] data) { super(data); }
    }

    /** 注册双向消息。 */
    public static void register() {
        int id = 0;
        CHANNEL.messageBuilder(Serverbound.class, id++, NetworkDirection.PLAY_TO_SERVER)
                .encoder(ForgeVoicePayload::encode)
                .decoder(buf -> new Serverbound(ForgeVoicePayload.decode(buf).data()))
                .consumerMainThread(ForgeVoicePayload::handleServer)
                .add();

        CHANNEL.messageBuilder(ForgeVoicePayload.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ForgeVoicePayload::encode)
                .decoder(ForgeVoicePayload::decode)
                .consumerMainThread(ForgeVoicePayload::handleClient)
                .add();

        LOG.info("Forge 语音通道已注册");
    }

    static void setManager(VoiceServerManager m) {
        manager = m;
    }

    // ── 处理 ────────────────────────────────────────────────

    static void handleOnServer(byte[] data, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null || manager == null) {
                return;
            }
            try {
                McPacket packet = McCodec.decode(data);
                manager.handlePacket(player, packet);
            } catch (ProtocolException e) {
                LOG.debug("收到非法语音包（来自 {}）: {}",
                        player.getName().getString(), e.getMessage());
            } catch (RuntimeException e) {
                LOG.warn("处理语音包失败", e);
            }
        });
        ctx.setPacketHandled(true);
    }

    static void handleOnClient(byte[] data, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> ForgeClient.accept(data));
        ctx.setPacketHandled(true);
    }

    // ── 发送 ────────────────────────────────────────────────

    public static void sendToPlayer(ServerPlayer player, McPacket packet) {
        if (player.connection == null || (!player.connection.connection.isMemoryConnection()
                && !CHANNEL.isRemotePresent(player.connection.connection))) {
            return;  // 客户端没装 mod
        }
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new ForgeVoicePayload(McCodec.encode(packet)));
    }

    public static void sendToAll(Iterable<ServerPlayer> players, McPacket packet) {
        for (ServerPlayer player : players) {
            sendToPlayer(player, packet);
        }
    }

    /** 客户端发给服务端。 */
    public static void sendToServer(McPacket packet) {
        CHANNEL.sendToServer(new Serverbound(McCodec.encode(packet)));
    }
}
