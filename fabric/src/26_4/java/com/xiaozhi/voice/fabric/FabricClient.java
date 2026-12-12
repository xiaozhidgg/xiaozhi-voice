package com.xiaozhi.voice.fabric;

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
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.UUID;

/** Fabric 26.4 客户端装配。只从 FabricVoiceClient 进入。 */
public final class FabricClient implements ClientEnvironment {
    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);
    private static ClientManager manager;
    private static KeyMapping keyPushToTalk;
    private static KeyMapping keyWhisper;
    private static KeyMapping keyGroups;

    private FabricClient() { }

    public static void registerKeys() {
        keyGroups = KeyMappingHelper.registerKeyMapping(VoiceGroupScreen.createKeyMapping());
        VoiceQuickControls.register(KeyMappingHelper::registerKeyMapping);
        keyPushToTalk = KeyMappingHelper.registerKeyMapping(VoiceHoldKeys.create(
                "key.xiaozhi_voice.push_to_talk", InputConstants.KEY_V, () -> manager));
        keyWhisper = KeyMappingHelper.registerKeyMapping(VoiceHoldKeys.create(
                "key.xiaozhi_voice.whisper", InputConstants.KEY_LALT, () -> manager));
    }

    public static void init() {
        ClientPlayNetworking.registerGlobalReceiver(VoicePayload.TYPE, (payload, context) -> {
            if (manager == null) return;
            try {
                manager.accept(McCodec.decode(payload.data()));
            } catch (ProtocolException e) {
                LOG.debug("收到非法语音包: {}", e.getMessage());
            }
        });
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            if (client.player == null) return;
            manager = new ClientManager(new FabricClient(), client.player.getUUID());
            manager.initialize();
            manager.sendHello();
            LOG.info("已进入服务器，开始语音握手");
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (manager != null) {
                manager.shutdown();
                manager = null;
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (manager != null && client.player != null) manager.tick();
            VoiceGroupScreen.handleKey(client, keyGroups, manager);
        });

        // addLast 不继承原版 HUD 的隐藏条件；隐藏界面时仍要逐帧采样按住键。
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(VoiceMod.MOD_ID, "hud"), gui -> {
            VoiceHoldKeys.refresh(manager);
            VoiceHud.render(gui, manager);
        });
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (screen instanceof AbstractContainerScreen<?>) {
                ScreenEvents.afterExtract(screen).register((current, gui) ->
                        VoiceHud.renderOverContainer(current, gui, manager));
            }
        });
    }

    @Override
    public PlayerView localPlayer() {
        return snapshot(Minecraft.getInstance().player);
    }

    @Override
    public PlayerView playerById(UUID uuid) {
        var level = Minecraft.getInstance().level;
        return level == null ? null : snapshot(level.getPlayerByUUID(uuid));
    }

    private static PlayerView snapshot(Player player) {
        if (player == null) return null;
        var pos = player.position();
        return new SimplePlayerView(player.getUUID(), new Vec3(pos.x, pos.y, pos.z), player.isSpectator(),
                player.level().dimension().identifier().toString(), player.getName().getString());
    }

    private record SimplePlayerView(UUID uuid, Vec3 position, boolean isSpectator,
                                    String dimension, String name) implements PlayerView {
        @Override public boolean isOnline() { return true; }
    }

    @Override
    public void sendToServer(McPacket packet) {
        if (ClientPlayNetworking.canSend(VoicePayload.TYPE)) {
            ClientPlayNetworking.send(new VoicePayload(McCodec.encode(packet)));
        }
    }

    @Override
    public InetSocketAddress mcServerAddress() {
        var listener = Minecraft.getInstance().getConnection();
        if (listener == null) return null;
        var connection = listener.getConnection();
        // 单人世界的 MC 通道是进程内连接，语音 UDP 则走回环地址。
        if (connection.isMemoryConnection()) return new InetSocketAddress("127.0.0.1", 0);
        return connection.getRemoteAddress() instanceof InetSocketAddress addr ? addr : null;
    }

    @Override
    public void scheduleVoiceTask(Runnable task) {
        Minecraft.getInstance().execute(task);
    }

    @Override
    public boolean isPushToTalkDown() {
        return VoiceHoldKeys.isDown(keyPushToTalk);
    }

    @Override
    public boolean isWhisperDown() {
        return VoiceHoldKeys.isDown(keyWhisper);
    }

    @Override
    public Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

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
        var u = Minecraft.getInstance().gameRenderer.mainCamera().upVector();
        return new Vec3(u.x(), u.y(), u.z());
    }

    @Override
    public void notifyPlayer(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.sendOverlayMessage(Component.literal("[小志语音] " + message));
    }

    @Override
    public void notifyError(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.sendSystemMessage(Component.literal("[小志语音] " + message).withStyle(ChatFormatting.RED));
        }
    }
}
