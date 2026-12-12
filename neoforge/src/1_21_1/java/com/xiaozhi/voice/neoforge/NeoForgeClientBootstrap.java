package com.xiaozhi.voice.neoforge;

import com.xiaozhi.voice.mc.client.VoiceGroupScreen;
import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.client.ClientEnvironment;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.server.PlayerView;
import net.minecraft.client.KeyMapping;
import com.xiaozhi.voice.mc.client.VoiceHoldKeys;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

import java.net.InetSocketAddress;
import java.util.UUID;

/**
 * NeoForge 客户端初始化。
 *
 * <p><b>这个类只在客户端加载。</b>它引用了 {@code Minecraft} 等客户端专用类，
 * 在专用服务器上加载会 NoClassDefFoundError，所以必须由
 * {@code Dist.CLIENT} 判断后才调用。
 */
final class NeoForgeClientBootstrap implements ClientEnvironment {

    private static NeoForgeClientBootstrap instance;

    /** 按键绑定：用 MC 原生 KeyMapping，玩家可在「选项 → 控制」里改。 */
    private static KeyMapping keyPushToTalk;
    private static KeyMapping keyWhisper;
    private static KeyMapping keyGroups;

    /** 注册按键。只在客户端调用（服务端没有 KeyMapping）。 */
    static void registerKeys(RegisterKeyMappingsEvent event) {
        keyPushToTalk = VoiceHoldKeys.create(
                "key.xiaozhi_voice.push_to_talk", org.lwjgl.glfw.GLFW.GLFW_KEY_V, NeoForgeVoice::clientManager);
        keyWhisper = VoiceHoldKeys.create(
                "key.xiaozhi_voice.whisper", org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_ALT, NeoForgeVoice::clientManager);
        event.register(keyPushToTalk);
        event.register(keyWhisper);
        keyGroups = VoiceGroupScreen.createKeyMapping();
        event.register(keyGroups);
        com.xiaozhi.voice.mc.client.VoiceQuickControls.register(event::register);
    }

    private NeoForgeClientBootstrap() {
    }

    static void init() {
        instance = new NeoForgeClientBootstrap();
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.RenderLevelStageEvent event) -> {
            if (event.getStage() != net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
            VoiceHoldKeys.refresh(NeoForgeVoice.clientManager());
            com.xiaozhi.voice.mc.client.VoiceCaptionBubbles.render(NeoForgeVoice.clientManager(), event.getPoseStack(),
                    Minecraft.getInstance().renderBuffers().bufferSource(), event.getCamera(), event.getFrustum(), event.getPartialTick().getGameTimeDeltaPartialTick(false));
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.ScreenEvent.Render.Post e) ->
                com.xiaozhi.voice.mc.client.VoiceHud.renderOverContainer(e.getScreen(), e.getGuiGraphics(),
                        NeoForgeVoice.clientManager(), NeoForgeClientBootstrap::drawFace));

        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn e) -> {
            NeoForgeClient.onJoin();
        });
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> {
            NeoForgeClient.onLeave();
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post e) -> {
            NeoForgeClient.tick();
            VoiceGroupScreen.handleKey(Minecraft.getInstance(), keyGroups, NeoForgeVoice.clientManager());
        });

    }

    /**
     * 注册 HUD。
     *
     * <p>NeoForge 1.21 用 {@code RegisterGuiLayersEvent} 往 Mojang 的分层渲染里
     * 加一层（Forge 那边对应的是 {@code AddGuiOverlayLayersEvent}，
     * 两者同源但事件名不同）。
     */
    static void registerHud(net.neoforged.bus.api.IEventBus modBus) {
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterGuiLayersEvent e) ->
                e.registerAboveAll(
                        net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(
                                "xiaozhi-voice", "hud"),
                        (gui, deltaTracker) -> drawHud(gui)));
    }

    /** 实际绘制：左上角三行文字。 */
private static void drawHud(net.minecraft.client.gui.GuiGraphics gui) {
        com.xiaozhi.voice.mc.client.VoiceHud.render(gui, NeoForgeVoice.clientManager(), NeoForgeClientBootstrap::drawFace);
    }

    /** 画玩家头像（脸 + 帽子层）。 */
    private static void drawFace(net.minecraft.client.gui.GuiGraphics gui,
                                 java.util.UUID uuid, int x, int y) {
        com.xiaozhi.voice.mc.client.VoiceHudFaces.draw(gui, uuid, x, y,
                player -> player.getSkin().texture(),
                info -> info.getSkin().texture(),
                id -> net.minecraft.client.resources.DefaultPlayerSkin.get(id).texture());
    }


    static ClientManager createManager(UUID playerId) {
        return new ClientManager(instance, playerId);
    }

    // ── ClientEnvironment ──────────────────────────────────

    @Override
    public PlayerView localPlayer() {
        LocalPlayer p = Minecraft.getInstance().player;
        return p == null ? null : new SimpleView(p.getUUID(), p.position(),
                p.isSpectator(), p.level().dimension().location().toString(),
                p.getName().getString());
    }

    @Override
    public PlayerView playerById(UUID uuid) {
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return null;
        }
        var p = level.getPlayerByUUID(uuid);
        return p == null ? null : new SimpleView(p.getUUID(), p.position(),
                p.isSpectator(), p.level().dimension().location().toString(),
                p.getName().getString());
    }

    @Override
    public void sendToServer(McPacket packet) {
        var connection = Minecraft.getInstance().getConnection();
        if (connection != null && (connection.getConnection().isMemoryConnection()
                || connection.hasChannel(NeoVoicePayload.TYPE))) {
            NeoNetworking.sendToServer(packet);
        }
    }

    @Override
    public InetSocketAddress mcServerAddress() {
        var conn = Minecraft.getInstance().getConnection();
        if (conn == null) {
            return null;
        }
        var addr = conn.getConnection().getRemoteAddress();
        return addr instanceof InetSocketAddress isa ? isa : null;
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
    public java.nio.file.Path configDir() {
        return net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get();
    }

    @Override
    public Vec3 cameraPosition() {
        var pos = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        return new Vec3(pos.x, pos.y, pos.z);
    }

    @Override
    public Vec3 cameraForward() {
        var f = Minecraft.getInstance().gameRenderer.getMainCamera().getLookVector();
        return new Vec3(f.x(), f.y(), f.z());
    }

    @Override
    public Vec3 cameraUp() {
        var u = Minecraft.getInstance().gameRenderer.getMainCamera().getUpVector();
        return new Vec3(u.x(), u.y(), u.z());
    }

    @Override
    public void notifyPlayer(String message) {
        NeoForgeClient.notify(message, true);
    }

    @Override
    public void notifyError(String message) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) {
            p.displayClientMessage(
                    Component.literal("[小志语音] " + message)
                            .withStyle(net.minecraft.ChatFormatting.RED), false);
        }
    }

    /** 简化的玩家视图。 */
    private record SimpleView(UUID uuid, net.minecraft.world.phys.Vec3 mcPos,
                              boolean spectator, String dimension, String name) implements PlayerView {

        @Override
        public UUID uuid() {
            return uuid;
        }

        @Override
        public com.xiaozhi.voice.audio.spatial.Vec3 position() {
            return new com.xiaozhi.voice.audio.spatial.Vec3(mcPos.x, mcPos.y, mcPos.z);
        }

        @Override
        public boolean isSpectator() {
            return spectator;
        }

        @Override
        public boolean isOnline() {
            return true;
        }

        @Override
        public String dimension() {
            return dimension;
        }

        @Override
        public String name() {
            return name;
        }
    }
}
