package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.network.CustomPayloadEvent;
import net.minecraftforge.network.ChannelBuilder;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.SimpleChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Forge 1.21.1 网络层。
 *
 * <p>与 1.20.1 的差异（已对照 Forge 1.21.1 源码确认）：
 * <ul>
 *   <li>通道用 {@link ChannelBuilder} 构建，不再用
 *       {@code NetworkRegistry.ChannelBuilder.named(...).networkProtocolVersion(Supplier)}</li>
 *   <li>协议版本是 {@code int} 而非 {@code Supplier<String>}</li>
 *   <li>handler 上下文是 {@link CustomPayloadEvent.Context}，
 *       旧的 {@code net.minecraftforge.network.NetworkEvent} 已被移除</li>
 *   <li>发送时 {@link PacketDistributor#PLAYER} 的 {@code with()}
 *       接收<b>直接的 {@code ServerPlayer}</b>，不是 Supplier</li>
 * </ul>
 *
 * <p>用 {@code .optional()} 而非严格的版本校验：没装 mod 的客户端仍能进服
 * （只是没有语音），这比直接拒绝连接友好得多。
 */
public final class ForgeNetworking121 {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    /** 加载器通道版本，独立于 Hello 使用的语音协议 v2。 */
    private static final int NETWORK_VERSION = 1;

    public static final SimpleChannel CHANNEL = ChannelBuilder
            .named(ResourceLocation.fromNamespaceAndPath("xiaozhi-voice", "main"))
            .networkProtocolVersion(NETWORK_VERSION)
            .optional()
            .simpleChannel();

    private static VoiceServerManager manager;

    private ForgeNetworking121() {
    }

    // SimpleChannel 依据运行时类型选择发送编号，两个方向必须使用不同的类。
    private static final class Serverbound extends ForgeVoicePayload121 {
        Serverbound(byte[] data) { super(data); }
    }

    /** 注册双向消息。 */
    public static void register() {
        CHANNEL.messageBuilder(Serverbound.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder(ForgeVoicePayload121::encode)
                .decoder(buf -> new Serverbound(ForgeVoicePayload121.decode(buf).data()))
                .consumerMainThread(ForgeNetworking121::onServerPayload)
                .add();

        CHANNEL.messageBuilder(ForgeVoicePayload121.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ForgeVoicePayload121::encode)
                .decoder(ForgeVoicePayload121::decode)
                .consumerMainThread(ForgeNetworking121::onClientPayload)
                .add();

        CHANNEL.build();
        LOG.info("Forge 语音通道已注册（1.21.1）");
    }

    static void setManager(VoiceServerManager m) {
        manager = m;
    }

    // ── 处理（consumerMainThread 已自动切主线程）──────────────

    private static void onServerPayload(ForgeVoicePayload121 payload,
                                        CustomPayloadEvent.Context ctx) {
        ServerPlayer player = ctx.getSender();
        if (player == null || manager == null) {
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
    }

    private static void onClientPayload(ForgeVoicePayload121 payload,
                                        CustomPayloadEvent.Context ctx) {
        ForgeClient121.accept(payload.data());
    }

    // ── 发送 ────────────────────────────────────────────────

    public static void sendToPlayer(ServerPlayer player, McPacket packet) {
        CHANNEL.send(new ForgeVoicePayload121(McCodec.encode(packet)),
                PacketDistributor.PLAYER.with(player));
    }

    public static void sendToAll(McPacket packet) {
        CHANNEL.send(new ForgeVoicePayload121(McCodec.encode(packet)),
                PacketDistributor.ALL.noArg());
    }

    /** 客户端发给服务端。 */
    public static void sendToServer(McPacket packet) {
        CHANNEL.send(new Serverbound(McCodec.encode(packet)),
                PacketDistributor.SERVER.noArg());
    }
}
