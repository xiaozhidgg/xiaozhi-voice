package com.xiaozhi.voice.neoforge;

import com.xiaozhi.voice.VoiceMod;
import com.xiaozhi.voice.mc.McPlayerSource;
import com.xiaozhi.voice.mc.VoiceCommand;
import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McPacket;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.UUID;

/**
 * NeoForge 1.21.1 主类。
 *
 * <p>同时持有服务端与客户端的语音管理器。客户端部分只在
 * {@link Dist#CLIENT} 环境初始化——专用服务器上不会加载那些引用
 * {@code Minecraft} 的类，否则会 NoClassDefFoundError。
 */
@Mod(VoiceMod.MOD_ID)
public class NeoForgeVoice {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);

    private static VoiceServerManager serverManager;
    private static Object clientManagerHolder;

    public NeoForgeVoice(IEventBus modBus) {
        VoiceMod.setLogger(new VoiceMod.Logger() {
            @Override
            public void info(String msg) {
                LOG.info(msg);
            }

            @Override
            public void warn(String msg) {
                LOG.warn(msg);
            }

            @Override
            public void warn(String msg, Throwable t) {
                LOG.warn(msg, t);
            }

            @Override
            public void error(String msg, Throwable t) {
                LOG.error(msg, t);
            }
        });

        // 网络载荷注册在 mod 事件总线
        modBus.addListener(NeoNetworking::register);

        // 游戏事件在 NeoForge 事件总线
        NeoForge.EVENT_BUS.addListener(this::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onServerTick);
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onPlayerJoin);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLeave);

        if (FMLEnvironment.dist == Dist.CLIENT) {
            // 按键必须在 mod 总线注册（客户端事件），且在 init 之前，
            // 否则第一帧的 isDown 查询会拿到 null
            modBus.addListener(NeoForgeClientBootstrap::registerKeys);
            NeoForgeClientBootstrap.registerHud(modBus);
            NeoForgeClientBootstrap.init();
        }

        VoiceMod.log("已加载（NeoForge 1.21.1）");
    }

    // ── 服务端生命周期 ──────────────────────────────────────

    private void onServerAboutToStart(ServerAboutToStartEvent event) {
        var server = event.getServer();
        Path configDir = server.getServerDirectory().resolve("config").resolve("xiaozhi-voice");

        serverManager = new VoiceServerManager(new VoiceServerManager.McPacketSender() {
            @Override
            public void sendToPlayer(ServerPlayer player, McPacket packet) {
                NeoNetworking.sendToPlayer(player, packet);
            }

            @Override
            public void sendToPlayerById(UUID playerId, McPacket packet) {
                ServerPlayer target = server.getPlayerList().getPlayer(playerId);
                if (target != null) {
                    NeoNetworking.sendToPlayer(target, packet);
                }
            }

            @Override
            public void sendToAll(McPacket packet) {
                NeoNetworking.sendToAll(server.getPlayerList().getPlayers(), packet);
            }
        }, new McPlayerSource(() -> server));

        serverManager.start(configDir);
        LOG.info("语音服务已装配，配置目录 {}", configDir);
    }

    private void onServerStopping(ServerStoppingEvent event) {
        if (serverManager != null) {
            serverManager.stop();
            serverManager = null;
        }
    }

    private void onServerTick(ServerTickEvent.Post event) {
        if (serverManager != null) {
            serverManager.tick();
        }
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        if (serverManager != null) {
            VoiceCommand.register(event.getDispatcher(), serverManager);
        }
    }

    private void onPlayerJoin(PlayerEvent.PlayerLoggedInEvent event) {
        if (serverManager != null && event.getEntity() instanceof ServerPlayer player) {
            serverManager.onPlayerJoin(player);
        }
    }

    private void onPlayerLeave(PlayerEvent.PlayerLoggedOutEvent event) {
        if (serverManager != null && event.getEntity() instanceof ServerPlayer player) {
            serverManager.onPlayerLeave(player);
        }
    }

    // ── 供其他类访问 ────────────────────────────────────────

    public static VoiceServerManager serverManager() {
        return serverManager;
    }

    /** 客户端管理器（类型为 Object 避免服务端加载客户端类）。 */
    public static com.xiaozhi.voice.client.ClientManager clientManager() {
        return clientManagerHolder instanceof com.xiaozhi.voice.client.ClientManager m ? m : null;
    }

    public static void initClientManager(UUID playerId) {
        clientManagerHolder = NeoForgeClientBootstrap.createManager(playerId);
    }

    public static void clearClientManager() {
        clientManagerHolder = null;
    }
}
