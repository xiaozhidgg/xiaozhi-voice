package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.VoiceMod;
import com.xiaozhi.voice.mc.McPlayerSource;
import com.xiaozhi.voice.mc.VoiceCommand;
import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.UUID;

/**
 * Forge 1.21.1 主类。
 *
 * <p>Forge 在 1.21 移除了旧的 {@code NetworkEvent} 上下文，改用
 * {@code ChannelBuilder} + {@code CustomPayloadEvent.Context}，
 * 所以 1.21.1 的网络层与 1.20.1 完全不同（见 {@code src/1_20_1}）。
 *
 * <p>客户端部分只在 {@link Dist#CLIENT} 环境初始化——专用服务器上不会加载
 * 那些引用 {@code Minecraft} 的类，否则会 NoClassDefFoundError。
 */
@Mod(VoiceMod.MOD_ID)
public class ForgeVoice {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);

    private static VoiceServerManager serverManager;
    private static Object clientManagerHolder;

    public ForgeVoice(IEventBus modBus) {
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

        ForgeNetworking121.register();

        MinecraftForge.EVENT_BUS.addListener(this::onServerAboutToStart);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStopping);
        MinecraftForge.EVENT_BUS.addListener(this::onServerTick);
        MinecraftForge.EVENT_BUS.addListener(this::onRegisterCommands);
        MinecraftForge.EVENT_BUS.addListener(this::onPlayerJoin);
        MinecraftForge.EVENT_BUS.addListener(this::onPlayerLeave);

        if (FMLEnvironment.dist == Dist.CLIENT) {
            // 按键必须在 mod 总线注册（客户端事件），且在 init 之前，
            // 否则第一帧的 isDown 查询会拿到 null
            modBus.addListener(ForgeClientBootstrap::registerKeys);
            ForgeClientBootstrap.registerHud(modBus);
            ForgeClientBootstrap.init();
        }

        VoiceMod.log("已加载（Forge 1.21.1）");
    }

    // ── 服务端生命周期 ──────────────────────────────────────

    private void onServerAboutToStart(ServerAboutToStartEvent event) {
        var server = event.getServer();
        Path configDir = Path.of(server.getServerDirectory().toString())
                .resolve("config").resolve("xiaozhi-voice");

        serverManager = new VoiceServerManager(new VoiceServerManager.McPacketSender() {
            @Override
            public void sendToPlayer(ServerPlayer player, McPacket packet) {
                ForgeNetworking121.sendToPlayer(player, packet);
            }

            @Override
            public void sendToPlayerById(UUID playerId, McPacket packet) {
                ServerPlayer target = server.getPlayerList().getPlayer(playerId);
                if (target != null) {
                    ForgeNetworking121.sendToPlayer(target, packet);
                }
            }

            @Override
            public void sendToAll(McPacket packet) {
                ForgeNetworking121.sendToAll(packet);
            }
        }, new McPlayerSource(() -> server));

        serverManager.start(configDir);
        ForgeNetworking121.setManager(serverManager);
        LOG.info("语音服务已装配，配置目录 {}", configDir);
    }

    private void onServerStopping(ServerStoppingEvent event) {
        if (serverManager != null) {
            serverManager.stop();
            ForgeNetworking121.setManager(null);
            serverManager = null;
        }
    }

    private void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && serverManager != null) {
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

    // ── 客户端管理器持有（用 Object 避免服务端加载客户端类）────────

    public static com.xiaozhi.voice.client.ClientManager clientManager() {
        return clientManagerHolder instanceof com.xiaozhi.voice.client.ClientManager m ? m : null;
    }

    public static void initClientManager(UUID playerId) {
        clientManagerHolder = ForgeClientBootstrap.createManager(playerId);
    }

    public static void clearClientManager() {
        clientManagerHolder = null;
    }
}
