package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.VoiceMod;
import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import net.minecraft.network.Connection;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.ChannelBuilder;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.SimpleChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Both sides register the same optional channel, independent of the voice handshake version. */
final class ForgeNetworking implements VoiceServerManager.McPacketSender {
    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);
    private static final int MAX_BYTES = 64 * 1024;
    private static final SimpleChannel CHANNEL = ChannelBuilder
            .named(Identifier.fromNamespaceAndPath(VoiceMod.MOD_ID, "main"))
            .networkProtocolVersion(1).optional().simpleChannel();

    // SimpleChannel routes outbound packets by their runtime class.
    private record Serverbound(byte[] data) {}
    private record Clientbound(byte[] data) {}

    private final MinecraftServer server;

    ForgeNetworking(MinecraftServer server) {
        this.server = server;
    }

    static void register(Supplier<VoiceServerManager> current, Consumer<McPacket> clientReceiver) {
        // Keep the 1.21.1 wire order: serverbound 0, clientbound 1, VarInt-prefixed bytes.
        var bytes = ByteBufCodecs.byteArray(MAX_BYTES);
        var play = CHANNEL.play();
        play.serverbound().addMain(Serverbound.class, bytes.map(Serverbound::new, Serverbound::data).cast(),
                (message, ctx) -> {
                    var player = ctx.getSender();
                    var manager = current.get();
                    if (player != null && manager != null) {
                        receive(message.data(), packet -> manager.handlePacket(player, packet));
                    }
                });
        play.clientbound().addMain(Clientbound.class, bytes.map(Clientbound::new, Clientbound::data).cast(),
                (message, ctx) -> receive(message.data(), clientReceiver));
        CHANNEL.build();
    }

    private static void receive(byte[] data, Consumer<McPacket> handler) {
        try {
            handler.accept(McCodec.decode(data));
        } catch (ProtocolException e) {
            LOG.debug("收到非法语音包: {}", e.getMessage());
        } catch (RuntimeException e) {
            LOG.warn("处理语音包失败", e);
        }
    }

    static void sendToServer(Connection connection, McPacket packet) {
        if (connection.isMemoryConnection() || CHANNEL.isRemotePresent(connection)) {
            CHANNEL.send(new Serverbound(McCodec.encode(packet)), connection);
        }
    }

    @Override public void sendToPlayer(ServerPlayer player, McPacket packet) {
        CHANNEL.send(new Clientbound(McCodec.encode(packet)), PacketDistributor.PLAYER.with(player));
    }

    @Override public void sendToPlayerById(UUID playerId, McPacket packet) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player != null) sendToPlayer(player, packet);
    }

    @Override public void sendToAll(McPacket packet) {
        CHANNEL.send(new Clientbound(McCodec.encode(packet)), PacketDistributor.ALL.noArg());
    }
}
