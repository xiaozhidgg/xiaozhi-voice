package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.VoiceMod;
import com.xiaozhi.voice.mc.McPlayerSource;
import com.xiaozhi.voice.mc.VoiceCommand;
import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Consumer;

/** Forge 67 uses per-event buses. Keep client event types out of this entry point. */
@Mod(ForgeVoice.MOD_ID)
public final class ForgeVoice {
    // FML mod IDs disallow '-'; the resource namespace and config path still use VoiceMod.MOD_ID.
    static final String MOD_ID = "xiaozhi_voice";
    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);
    private VoiceServerManager manager;

    public ForgeVoice(FMLJavaModLoadingContext context) {
        VoiceMod.setLogger(new VoiceMod.Logger() {
            @Override public void info(String msg) { LOG.info(msg); }
            @Override public void warn(String msg) { LOG.warn(msg); }
            @Override public void warn(String msg, Throwable t) { LOG.warn(msg, t); }
            @Override public void error(String msg, Throwable t) { LOG.error(msg, t); }
        });

        Consumer<McPacket> clientReceiver = ignored -> {};
        if (FMLEnvironment.dist == Dist.CLIENT) {
            clientReceiver = ForgeClientBootstrap.init();
        }
        ForgeNetworking.register(() -> manager, clientReceiver);

        ServerAboutToStartEvent.BUS.addListener(this::start);
        ServerStoppingEvent.BUS.addListener(event -> stop());
        TickEvent.ServerTickEvent.Post.BUS.addListener(event -> {
            if (manager != null) manager.tick();
        });
        RegisterCommandsEvent.BUS.addListener(event ->
                VoiceCommand.registerDeferred(event.getDispatcher(), source -> manager));
        PlayerEvent.PlayerLoggedInEvent.BUS.addListener(event -> {
            if (manager != null && event.getEntity() instanceof ServerPlayer player) {
                manager.onPlayerJoin(player);
            }
        });
        PlayerEvent.PlayerLoggedOutEvent.BUS.addListener(event -> {
            if (manager != null && event.getEntity() instanceof ServerPlayer player) {
                manager.onPlayerLeave(player);
            }
        });
        VoiceMod.log("已加载（Forge 26.4）");
    }

    private void start(ServerAboutToStartEvent event) {
        var server = event.getServer();
        var config = server.getServerDirectory().resolve("config").resolve(VoiceMod.MOD_ID);
        manager = new VoiceServerManager(new ForgeNetworking(server), new McPlayerSource(() -> server));
        manager.start(config);
        LOG.info("语音服务已装配，配置目录 {}", config);
    }

    private void stop() {
        var previous = manager;
        manager = null;
        if (previous != null) previous.stop();
    }
}
