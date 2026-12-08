package com.xiaozhi.voice.fabric;

import com.xiaozhi.voice.mc.ConfigMenuRenderer;
import com.xiaozhi.voice.mc.McPlayerSource;
import com.xiaozhi.voice.mc.VoiceCommand;
import com.xiaozhi.voice.mc.VoiceServerManager;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * Fabric 服务端装配。
 *
 * <p>把 MC 的生命周期事件接到 {@link VoiceServerManager} 上。
 * 这里只做"接线"，业务逻辑都在 common / common-mc 里。
 */
public final class FabricServer {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    private static VoiceServerManager manager;
    private static MinecraftServer server;

    private FabricServer() {
    }

    /** 只在服务端线程调用；不把旧连接的包交给新打开的世界。 */
    static VoiceServerManager managerFor(MinecraftServer source) {
        return source == server ? manager : null;
    }

    /** 绑定独立服务端和单人世界的生命周期。 */
    public static void init() {
        ServerLifecycleEvents.SERVER_STARTING.register(s -> {
            server = s;
            Path configDir = s.getServerDirectory().resolve("config").resolve("xiaozhi-voice");

            manager = new VoiceServerManager(
                    new VoiceServerManager.McPacketSender() {
                        @Override
                        public void sendToPlayer(ServerPlayer player, com.xiaozhi.voice.protocol.McPacket packet) {
                            FabricNetworking.sendToPlayer(player, packet);
                        }

                        @Override
                        public void sendToPlayerById(java.util.UUID playerId,
                                                     com.xiaozhi.voice.protocol.McPacket packet) {
                            if (server == null) {
                                return;
                            }
                            ServerPlayer target = server.getPlayerList().getPlayer(playerId);
                            if (target != null) {
                                FabricNetworking.sendToPlayer(target, packet);
                            }
                        }

                        @Override
                        public void sendToAll(com.xiaozhi.voice.protocol.McPacket packet) {
                            if (server != null) {
                                FabricNetworking.sendToAll(
                                        server.getPlayerList().getPlayers(), packet);
                            }
                        }
                    },
                    new McPlayerSource(() -> server)
            );

            manager.start(configDir);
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

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                VoiceCommand.registerDeferred(dispatcher, source -> managerFor(source.getServer())));
    }

    /** 配置菜单需要暴露给客户端命令（可选）。 */
    public static void showMenu(ServerPlayer player) {
        if (manager == null) {
            player.sendSystemMessage(ConfigMenuRenderer.error("语音服务未启动"));
            return;
        }
        for (var line : ConfigMenuRenderer.build(manager.config())) {
            player.sendSystemMessage(line);
        }
    }
}
