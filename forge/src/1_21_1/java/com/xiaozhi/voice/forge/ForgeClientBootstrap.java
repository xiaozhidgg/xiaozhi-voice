package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.mc.client.VoiceGroupScreen;
import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.client.ClientEnvironment;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.server.PlayerView;
import net.minecraft.client.KeyMapping;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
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
final class ForgeClientBootstrap implements ClientEnvironment {

    private static ForgeClientBootstrap instance;

    /** 按键绑定：用 MC 原生 KeyMapping，玩家可在「选项 → 控制」里改。 */
    private static KeyMapping keyPushToTalk;
    private static KeyMapping keyWhisper;
    private static KeyMapping keyGroups;

    /**
     * 注册按键。
     *
     * <p>只在客户端调用（服务端没有 KeyMapping，也没有这个事件）。
     */
    static void registerKeys(RegisterKeyMappingsEvent event) {
        keyPushToTalk = new KeyMapping("key.xiaozhi_voice.push_to_talk",
                InputConstants.Type.KEYSYM, org.lwjgl.glfw.GLFW.GLFW_KEY_V,
                "category.xiaozhi_voice");
        keyWhisper = new KeyMapping("key.xiaozhi_voice.whisper",
                InputConstants.Type.KEYSYM, org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_ALT,
                "category.xiaozhi_voice");
        event.register(keyPushToTalk);
        event.register(keyWhisper);
        keyGroups = VoiceGroupScreen.createKeyMapping();
        event.register(keyGroups);
        com.xiaozhi.voice.mc.client.VoiceQuickControls.register(event::register);
    }

    private ForgeClientBootstrap() {
    }

    static void init() {
        instance = new ForgeClientBootstrap();

        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn e) -> {
            ForgeClient121.onJoin();
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> {
            ForgeClient121.onLeave();
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.TickEvent.ClientTickEvent e) -> {
            if (e.phase == net.minecraftforge.event.TickEvent.Phase.END) {
                ForgeClient121.tick();
                VoiceGroupScreen.handleKey(Minecraft.getInstance(), keyGroups, ForgeVoice.clientManager());
            }
        });

    }

    /**
     * 注册 HUD。
     *
     * <p>Forge 1.20.5 起移除了 {@code RenderGuiEvent}（Mojang 改成分层渲染），
     * 改用 {@code AddGuiOverlayLayersEvent} 往层栈里加一层。
     * 这是 mod 总线事件，所以总线由主类传进来。
     */
    static void registerHud(net.minecraftforge.eventbus.api.IEventBus modBus) {
        modBus.addListener((net.minecraftforge.client.event.AddGuiOverlayLayersEvent e) ->
                e.getLayeredDraw().add(
                        net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(
                                "xiaozhi-voice", "hud"),
                        (gui, deltaTracker) -> drawHud(gui)));
    }

    /** 实际绘制：左上角三行文字。 */
private static void drawHud(net.minecraft.client.gui.GuiGraphics gui) {
        var mgr = ForgeVoice.clientManager();
        if (mgr == null) {
            return;
        }
        var speakers = mgr.speakers();
        if (speakers.isEmpty()) {
            return;
        }
        var pos = mgr.hudPosition();
        int screenW = gui.guiWidth();
        int screenH = gui.guiHeight();

        String longest = "";
        for (var sp : speakers) {
            if (sp.name().length() > longest.length()) {
                longest = sp.name();
            }
        }
        int originX = pos.renderX(screenW, longest);
        int originY = pos.renderY(screenH, speakers.size());

        handleDrag(pos, screenW, screenH, speakers.size(), longest);

        var font = Minecraft.getInstance().font;
        for (int i = 0; i < speakers.size(); i++) {
            var sp = speakers.get(i);
            int fx = originX;
            int fy = originY + com.xiaozhi.voice.client.HudLayout.rowY(i);

            drawFace(gui, sp.uuid(), fx, fy);

            if (sp.speaking()) {
                gui.renderOutline(fx - 1, fy - 1,
                        com.xiaozhi.voice.client.HudLayout.FACE_SIZE + 2,
                        com.xiaozhi.voice.client.HudLayout.FACE_SIZE + 2, 0xFF55FF55);
            } else if (sp.isSelf()) {
                gui.renderOutline(fx - 1, fy - 1,
                        com.xiaozhi.voice.client.HudLayout.FACE_SIZE + 2,
                        com.xiaozhi.voice.client.HudLayout.FACE_SIZE + 2, 0x60FFFFFF);
            }

            if (pos.showNames()) {
                gui.drawString(font,
                        com.xiaozhi.voice.client.HudLayout.truncate(sp.name()),
                        fx + com.xiaozhi.voice.client.HudLayout.FACE_SIZE
                                + com.xiaozhi.voice.client.HudLayout.NAME_GAP,
                        fy + 4, sp.speaking() ? 0xFF55FF55 : 0xFFAAAAAA);
            }
        }

        com.xiaozhi.voice.mc.client.VoiceQuickControls.render(gui, originX, originY + speakers.size()
                * com.xiaozhi.voice.client.HudLayout.ROW_HEIGHT + 2);
        if (pos.isDragging()) {
            gui.drawString(font, "松开保存位置", originX,
                    originY + speakers.size()
                            * com.xiaozhi.voice.client.HudLayout.ROW_HEIGHT + 2, 0xFFFFDD55);
        }
    }

    /** 画玩家头像（脸 + 帽子层）。 */
    private static void drawFace(net.minecraft.client.gui.GuiGraphics gui,
                                 java.util.UUID uuid, int x, int y) {
        com.xiaozhi.voice.mc.client.VoiceHudFaces.draw(gui, uuid, x, y,
                player -> player.getSkin().texture(),
                info -> info.getSkin().texture(),
                id -> net.minecraft.client.resources.DefaultPlayerSkin.get(id).texture());
    }

    /** 拖拽：轮询鼠标左键与光标位置。 */
    private static void handleDrag(com.xiaozhi.voice.client.HudPosition pos,
                                   int screenW, int screenH, int count, String longest) {
        Minecraft mc = Minecraft.getInstance();
        var mgr = ForgeVoice.clientManager();
        if (mc.screen != null) {
            if (pos.isDragging()) {
                pos.endDrag();
                if (mgr != null) {
                    mgr.saveHudPosition();
                }
            }
            return;
        }
        long win = mc.getWindow().getWindow();
        boolean down = org.lwjgl.glfw.GLFW.glfwGetMouseButton(
                win, org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT)
                == org.lwjgl.glfw.GLFW.GLFW_PRESS;
        double[] mx = new double[1];
        double[] my = new double[1];
        org.lwjgl.glfw.GLFW.glfwGetCursorPos(win, mx, my);
        double scale = mc.getWindow().getGuiScale();
        int gx = (int) (mx[0] / scale);
        int gy = (int) (my[0] / scale);

        if (down) {
            if (!pos.isDragging()) {
                pos.beginDrag(gx, gy, screenW, screenH, count, longest);
            } else {
                pos.updateDrag(gx, gy, screenW, screenH, count, longest);
            }
        } else if (pos.isDragging()) {
            pos.endDrag();
            if (mgr != null) {
                mgr.saveHudPosition();
            }
        }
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
        ForgeNetworking121.sendToServer(packet);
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
    public boolean isPushToTalkDown() {
        return keyPushToTalk != null && keyPushToTalk.isDown();
    }

    @Override
    public boolean isWhisperDown() {
        return keyWhisper != null && keyWhisper.isDown();
    }

    @Override
    public java.nio.file.Path configDir() {
        return net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get();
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
        ForgeClient121.notify(message, true);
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
