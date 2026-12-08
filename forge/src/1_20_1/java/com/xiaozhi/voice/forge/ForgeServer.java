package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.mc.McPlayerSource;
import com.xiaozhi.voice.mc.VoiceCommand;
import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.UUID;

/**
 * Forge 服务端装配。
 *
 * <p>只做"接线"：把 MC 事件接到 {@link VoiceServerManager} 上。
 *
 * <p>为什么用 {@code TickEvent.ServerTickEvent} + phase 判断而不是
 * {@code ServerTickEvent.Post}：前者在 1.20.1 与 1.21.1 都存在，
 * 后者是 1.21 新增的，用前者可以两版共用一份代码。
 */
public final class ForgeServer {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    private static VoiceServerManager manager;
    private static MinecraftServer server;

    private ForgeServer() {
    }

    public static void init() {
        MinecraftForge.EVENT_BUS.addListener(ForgeServer::onServerAboutToStart);
        MinecraftForge.EVENT_BUS.addListener(ForgeServer::onServerStopping);
        MinecraftForge.EVENT_BUS.addListener(ForgeServer::onServerTick);
        MinecraftForge.EVENT_BUS.addListener(ForgeServer::onRegisterCommands);
        MinecraftForge.EVENT_BUS.addListener(ForgeServer::onPlayerJoin);
        MinecraftForge.EVENT_BUS.addListener(ForgeServer::onPlayerLeave);
    }

    private static void onServerAboutToStart(ServerAboutToStartEvent event) {
        server = event.getServer();
        // 1.20.1 返回 File，1.21.1 返回 Path —— 用 toString 统一（两版都有）
        Path configDir = Path.of(server.getServerDirectory().toString())
                .resolve("config").resolve("xiaozhi-voice");

        manager = new VoiceServerManager(new VoiceServerManager.McPacketSender() {
            @Override
            public void sendToPlayer(ServerPlayer player, McPacket packet) {
                ForgeNetworking.sendToPlayer(player, packet);
            }

            @Override
            public void sendToPlayerById(UUID playerId, McPacket packet) {
                if (server == null) {
                    return;
                }
                ServerPlayer target = server.getPlayerList().getPlayer(playerId);
                if (target != null) {
                    ForgeNetworking.sendToPlayer(target, packet);
                }
            }

            @Override
            public void sendToAll(McPacket packet) {
                if (server != null) {
                    ForgeNetworking.sendToAll(server.getPlayerList().getPlayers(), packet);
                }
            }
        }, new McPlayerSource(() -> server));

        manager.start(configDir);
        ForgeNetworking.setManager(manager);
        LOG.info("语音服务已装配，配置目录 {}", configDir);
    }

    private static void onServerStopping(ServerStoppingEvent event) {
        if (manager != null) {
            manager.stop();
            ForgeNetworking.setManager(null);
            manager = null;
        }
        server = null;
    }

    private static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && manager != null) {
            manager.tick();
        }
    }

    private static void onRegisterCommands(RegisterCommandsEvent event) {
        VoiceCommand.registerDeferred(event.getDispatcher(), source -> source.getServer() == server ? manager : null);
    }

    private static void onPlayerJoin(PlayerEvent.PlayerLoggedInEvent event) {
        if (manager != null && event.getEntity() instanceof ServerPlayer player) {
            manager.onPlayerJoin(player);
        }
    }

    private static void onPlayerLeave(PlayerEvent.PlayerLoggedOutEvent event) {
        if (manager != null && event.getEntity() instanceof ServerPlayer player) {
            manager.onPlayerLeave(player);
        }
    }

    /** 客户端初始化（只在 CLIENT 端调用）。 */
    static void initClientIfNeeded() {
        if (FMLEnvironment.dist.isClient()) {
            // 1.20.1 没有构造注入的 IEventBus，从上下文取 mod 总线。
            // 按键必须在 init 之前注册，否则首帧查 isDown 会是 null。
            var modBus = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext
                    .get().getModEventBus();
            modBus.addListener(ForgeClientBootstrap::registerKeys);
            ForgeClientBootstrap.init();
        }
    }
}
