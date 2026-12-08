package com.xiaozhi.voice.fabric;

import com.xiaozhi.voice.mc.McPlayerSource;
import com.xiaozhi.voice.mc.VoiceCommand;
import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McPacket;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.UUID;

/** Fabric 1.20.1 服务端装配。 */
public final class FabricServer {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    private static VoiceServerManager manager;
    private static MinecraftServer server;

    private FabricServer() {
    }

    public static void init() {
        ServerLifecycleEvents.SERVER_STARTING.register(s -> {
            server = s;
            // 1.20.1 的 getServerDirectory() 返回 File（1.21.1 才改成 Path）
            Path configDir = s.getServerDirectory().toPath()
                    .resolve("config").resolve("xiaozhi-voice");

            manager = new VoiceServerManager(new VoiceServerManager.McPacketSender() {
                @Override
                public void sendToPlayer(ServerPlayer player, McPacket packet) {
                    FabricNetworking.sendToPlayer(player, packet);
                }

                @Override
                public void sendToPlayerById(UUID playerId, McPacket packet) {
                    if (server == null) {
                        return;
                    }
                    ServerPlayer target = server.getPlayerList().getPlayer(playerId);
                    if (target != null) {
                        FabricNetworking.sendToPlayer(target, packet);
                    }
                }

                @Override
                public void sendToAll(McPacket packet) {
                    if (server != null) {
                        FabricNetworking.sendToAll(server.getPlayerList().getPlayers(), packet);
                    }
                }
            }, new McPlayerSource(() -> server));

            manager.start(configDir);
            FabricNetworking.registerServer(manager);
            LOG.info("语音服务已装配，配置目录 {}", configDir);
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(s -> {
            if (manager != null) {
                manager.stop();
                manager = null;
            }
            server = null;
        });

        ServerTickEvents.END_SERVER_TICK.register(s -> {
            if (manager != null) {
                manager.tick();
            }
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> {
            if (manager != null) {
                manager.onPlayerJoin(handler.getPlayer());
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, s) -> {
            if (manager != null) {
                manager.onPlayerLeave(handler.getPlayer());
            }
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> {
            if (manager != null) {
                VoiceCommand.register(dispatcher, manager);
            }
        });
    }
}
