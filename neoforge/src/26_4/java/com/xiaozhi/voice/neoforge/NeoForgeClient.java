package com.xiaozhi.voice.neoforge;

import com.mojang.blaze3d.platform.InputConstants;
import com.xiaozhi.voice.VoiceMod;
import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.client.ClientEnvironment;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.mc.client.VoiceGroupScreen;
import com.xiaozhi.voice.mc.client.VoiceHoldKeys;
import com.xiaozhi.voice.mc.client.VoiceHud;
import com.xiaozhi.voice.mc.client.VoiceQuickControls;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import com.xiaozhi.voice.server.PlayerView;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterHudLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.UUID;

/** FML 在物理客户端单独装载此入口。 */
@Mod(value = NeoForgeVoice.MOD_ID, dist = Dist.CLIENT)
public final class NeoForgeClient implements ClientEnvironment {
    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);
    private ClientManager manager;
    private KeyMapping pushToTalk;
    private KeyMapping whisper;
    private KeyMapping groups;

    public NeoForgeClient(IEventBus modBus) {
        modBus.addListener(this::registerKeys);
        modBus.addListener((RegisterClientPayloadHandlersEvent event) ->
                event.register(NeoVoicePayload.TYPE, (payload, context) -> accept(payload.data())));
        modBus.addListener((RegisterHudLayersEvent event) -> event.registerAboveAll(
                Identifier.fromNamespaceAndPath(VoiceMod.MOD_ID, "hud"),
                gui -> VoiceHud.render(gui, manager)));

        NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Pre event) -> VoiceHoldKeys.refresh(manager));
        NeoForge.EVENT_BUS.addListener((ScreenEvent.Render.Post event) ->
                VoiceHud.renderOverContainer(event.getScreen(), event.getGuiGraphics(), manager));
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> {
            manager = new ClientManager(this, event.getPlayer().getUUID());
            manager.initialize();
            manager.sendHello();
        });
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            if (manager != null) {
                manager.shutdown();
                manager = null;
            }
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> {
            Minecraft mc = Minecraft.getInstance();
            if (manager != null && mc.player != null) manager.tick();
            VoiceGroupScreen.handleKey(mc, groups, manager);
        });
    }

    private void registerKeys(RegisterKeyMappingsEvent event) {
        pushToTalk = VoiceHoldKeys.create("key.xiaozhi_voice.push_to_talk", InputConstants.KEY_V, () -> manager);
        whisper = VoiceHoldKeys.create("key.xiaozhi_voice.whisper", InputConstants.KEY_LALT, () -> manager);
        groups = VoiceGroupScreen.createKeyMapping();
        event.register(pushToTalk);
        event.register(whisper);
        event.register(groups);
        VoiceQuickControls.register(event::register);
    }

    private void accept(byte[] data) {
        if (manager == null) return;
        try {
            manager.accept(McCodec.decode(data));
        } catch (ProtocolException e) {
            LOG.debug("收到非法语音包: {}", e.getMessage());
        } catch (RuntimeException e) {
            LOG.warn("处理语音包失败", e);
        }
    }

    @Override
    public PlayerView localPlayer() {
        return view(Minecraft.getInstance().player);
    }

    @Override
    public PlayerView playerById(UUID uuid) {
        var level = Minecraft.getInstance().level;
        return level == null ? null : view(level.getPlayerByUUID(uuid));
    }

    private static PlayerView view(Player player) {
        if (player == null) return null;
        var pos = player.position();
        return new SimpleView(player.getUUID(), new Vec3(pos.x, pos.y, pos.z), player.isSpectator(),
                player.level().dimension().identifier().toString(), player.getName().getString());
    }

    private record SimpleView(UUID uuid, Vec3 position, boolean isSpectator,
                              String dimension, String name) implements PlayerView {
        @Override public boolean isOnline() { return true; }
    }

    @Override
    public void sendToServer(McPacket packet) {
        var listener = Minecraft.getInstance().getConnection();
        if (listener == null) return;
        var connection = listener.getConnection();
        if (connection.isMemoryConnection() || NetworkRegistry.hasChannel(
                connection, ConnectionProtocol.PLAY, NeoVoicePayload.TYPE.id())) {
            ClientPacketDistributor.sendToServer(new NeoVoicePayload(McCodec.encode(packet)));
        }
    }

    @Override
    public InetSocketAddress mcServerAddress() {
        var listener = Minecraft.getInstance().getConnection();
        if (listener != null && listener.getConnection().isMemoryConnection()) return new InetSocketAddress("127.0.0.1", 0);
        return listener != null && listener.getConnection().getRemoteAddress() instanceof InetSocketAddress addr
                ? addr : null;
    }

    @Override public void scheduleVoiceTask(Runnable task) { Minecraft.getInstance().execute(task); }
    @Override public boolean isPushToTalkDown() { return VoiceHoldKeys.isDown(pushToTalk); }
    @Override public boolean isWhisperDown() { return VoiceHoldKeys.isDown(whisper); }
    @Override public Path configDir() { return FMLPaths.CONFIGDIR.get(); }

    @Override
    public Vec3 cameraPosition() {
        var pos = Minecraft.getInstance().gameRenderer.mainCamera().position();
        return new Vec3(pos.x, pos.y, pos.z);
    }

    @Override
    public Vec3 cameraForward() {
        var f = Minecraft.getInstance().gameRenderer.mainCamera().forwardVector();
        return new Vec3(f.x(), f.y(), f.z());
    }

    @Override
    public Vec3 cameraUp() {
        var up = Minecraft.getInstance().gameRenderer.mainCamera().upVector();
        return new Vec3(up.x(), up.y(), up.z());
    }

    @Override
    public void notifyPlayer(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.sendOverlayMessage(Component.literal("[小志语音] " + message));
    }

    @Override
    public void notifyError(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.sendSystemMessage(Component.literal("[小志语音] " + message).withStyle(ChatFormatting.RED));
    }
}
