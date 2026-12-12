package com.xiaozhi.voice.forge;

import com.mojang.blaze3d.platform.InputConstants;
import com.xiaozhi.voice.VoiceMod;
import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.client.ClientEnvironment;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.mc.client.VoiceGroupScreen;
import com.xiaozhi.voice.mc.client.VoiceHoldKeys;
import com.xiaozhi.voice.mc.client.VoiceHud;
import com.xiaozhi.voice.mc.client.VoiceQuickControls;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.server.PlayerView;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.loading.FMLPaths;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Consumer;

/** Loaded only on the physical client, including single-player. */
final class ForgeClientBootstrap implements ClientEnvironment {
    private ClientManager manager;
    private KeyMapping pushToTalk;
    private KeyMapping whisper;
    private KeyMapping groups;

    static Consumer<McPacket> init() {
        var client = new ForgeClientBootstrap();
        return packet -> {
            if (client.manager != null) client.manager.accept(packet);
        };
    }

    private ForgeClientBootstrap() {
        RegisterKeyMappingsEvent.BUS.addListener(this::registerKeys);
        ClientPlayerNetworkEvent.LoggingIn.BUS.addListener(event -> join(event.getPlayer().getUUID()));
        ClientPlayerNetworkEvent.LoggingOut.BUS.addListener(event -> leave());
        TickEvent.ClientTickEvent.Post.BUS.addListener(event -> tick());
        // Sample even when the HUD is hidden or an inventory is open.
        TickEvent.RenderTickEvent.Pre.BUS.addListener(event -> VoiceHoldKeys.refresh(manager));
        AddGuiOverlayLayersEvent.BUS.addListener(event -> event.getLayeredDraw().add(
                Identifier.fromNamespaceAndPath(VoiceMod.MOD_ID, "hud"),
                (gui, delta) -> VoiceHud.render(gui, manager)));
        ScreenEvent.Render.Post.BUS.addListener(event ->
                VoiceHud.renderOverContainer(event.getScreen(), event.getGuiGraphics(), manager));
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

    private void join(UUID id) {
        leave();
        manager = new ClientManager(this, id);
        manager.initialize();
        manager.sendHello();
    }

    private void leave() {
        var previous = manager;
        manager = null;
        if (previous != null) previous.shutdown();
    }

    private void tick() {
        var mc = Minecraft.getInstance();
        if (manager != null && mc.player != null) manager.tick();
        VoiceGroupScreen.handleKey(mc, groups, manager);
    }

    private record View(UUID uuid, Vec3 position, boolean isSpectator, String dimension, String name)
            implements PlayerView {
        @Override public boolean isOnline() { return true; }
    }

    private static PlayerView view(Player player) {
        if (player == null) return null;
        var pos = player.position();
        return new View(player.getUUID(), new Vec3(pos.x, pos.y, pos.z), player.isSpectator(),
                player.level().dimension().identifier().toString(), player.getName().getString());
    }

    @Override public PlayerView localPlayer() {
        return view(Minecraft.getInstance().player);
    }

    @Override public PlayerView playerById(UUID uuid) {
        var level = Minecraft.getInstance().level;
        return level == null ? null : view(level.getPlayerByUUID(uuid));
    }

    @Override public void sendToServer(McPacket packet) {
        var listener = Minecraft.getInstance().getConnection();
        if (listener != null) ForgeNetworking.sendToServer(listener.getConnection(), packet);
    }

    @Override public InetSocketAddress mcServerAddress() {
        var listener = Minecraft.getInstance().getConnection();
        if (listener == null) return null;
        if (listener.getConnection().isMemoryConnection()) return new InetSocketAddress("127.0.0.1", 0);
        var addr = listener.getConnection().getRemoteAddress();
        return addr instanceof InetSocketAddress inet ? inet : null;
    }

    @Override public void scheduleVoiceTask(Runnable task) { Minecraft.getInstance().execute(task); }
    @Override public boolean isPushToTalkDown() { return VoiceHoldKeys.isDown(pushToTalk); }
    @Override public boolean isWhisperDown() { return VoiceHoldKeys.isDown(whisper); }
    @Override public Path configDir() { return FMLPaths.CONFIGDIR.get(); }

    @Override public Vec3 cameraPosition() {
        var pos = Minecraft.getInstance().gameRenderer.mainCamera().position();
        return new Vec3(pos.x, pos.y, pos.z);
    }

    @Override public Vec3 cameraForward() {
        var forward = Minecraft.getInstance().gameRenderer.mainCamera().forwardVector();
        return new Vec3(forward.x(), forward.y(), forward.z());
    }

    @Override public Vec3 cameraUp() {
        var up = Minecraft.getInstance().gameRenderer.mainCamera().upVector();
        return new Vec3(up.x(), up.y(), up.z());
    }

    @Override public void notifyPlayer(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.sendOverlayMessage(Component.literal("[小志语音] " + message));
    }

    @Override public void notifyError(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.sendSystemMessage(Component.literal("[小志语音] " + message).withStyle(ChatFormatting.RED));
        }
    }
}
