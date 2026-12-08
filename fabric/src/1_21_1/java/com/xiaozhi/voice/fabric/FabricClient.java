package com.xiaozhi.voice.fabric;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.client.ClientEnvironment;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.mc.McPlayerSource;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.HelloPacket;
import com.xiaozhi.voice.protocol.packet.PlayerStatePacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import com.xiaozhi.voice.server.PlayerView;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.util.UUID;

/**
 * Fabric 1.21.1 客户端装配。
 *
 * <p>把 MC 的客户端环境接给 {@link ClientManager}：
 * 收包分发给状态机、每 tick 驱动音频管线、提供相机与按键状态。
 *
 * <p>按键：默认 V 按住说话、左 Alt 耳语，均可在「选项 → 控制」里改
 * （用 MC 原生 KeyMapping，不是硬编码键码）。
 */
public final class FabricClient implements ClientEnvironment {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    private static ClientManager manager;
    private static FabricClient environment;

    /**
     * 按键绑定。用 MC 原生 KeyMapping 而非直查 GLFW 键码，
     * 这样玩家能在「选项 → 控制」里改键，且自动持久化到 options.txt。
     */
    private static KeyMapping keyPushToTalk;
    private static KeyMapping keyWhisper;

    private FabricClient() {
    }

    public static void init() {
        environment = new FabricClient();

        ClientPlayNetworking.registerGlobalReceiver(VoicePayload.TYPE, (payload, context) -> {
            // 网络回调在客户端主线程执行（Fabric 保证），可直接处理
            try {
                McPacket packet = McCodec.decode(payload.data());
                dispatch(packet);
            } catch (ProtocolException e) {
                LOG.debug("收到非法语音包: {}", e.getMessage());
            }
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            if (client.player == null) {
                return;
            }
            manager = new ClientManager(environment, client.player.getUUID());
            manager.initialize();
            // 主动握手
            environment.sendToServer(HelloPacket.create(clientVersion()));
            LOG.info("已进入服务器，开始语音握手");
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (manager != null) {
                manager.shutdown();
                manager = null;
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (manager != null && client.player != null) {
                manager.tick();
            }
        });

        registerHud();
    }

    /** 左上角 HUD：说话的玩家头像（自己常驻）+ 名字 + 说话高亮。 */
    private static void registerHud() {
        net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT
                .register((gui, tickDelta) -> drawHud(gui));
    }

    private static void drawHud(net.minecraft.client.gui.GuiGraphics gui) {
        if (manager == null) {
            return;
        }
        var speakers = manager.speakers();
        if (speakers.isEmpty()) {
            return;
        }
        var pos = manager.hudPosition();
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

        handleDrag(pos, originX, originY, screenW, screenH, speakers.size(), longest);

        var font = Minecraft.getInstance().font;
        Minecraft mc = Minecraft.getInstance();
        boolean canDrag = mc.screen == null;

        for (int i = 0; i < speakers.size(); i++) {
            var sp = speakers.get(i);
            int fx = originX;
            int fy = originY + com.xiaozhi.voice.client.HudLayout.rowY(i);

            drawFace(gui, sp.uuid(), fx, fy);

            // 说话的人在头像外面套一圈高亮
            if (sp.speaking()) {
                gui.renderOutline(fx - 1, fy - 1,
                        com.xiaozhi.voice.client.HudLayout.FACE_SIZE + 2,
                        com.xiaozhi.voice.client.HudLayout.FACE_SIZE + 2,
                        0xFF55FF55);
            } else if (sp.isSelf()) {
                gui.renderOutline(fx - 1, fy - 1,
                        com.xiaozhi.voice.client.HudLayout.FACE_SIZE + 2,
                        com.xiaozhi.voice.client.HudLayout.FACE_SIZE + 2,
                        0x60FFFFFF);
            }

            if (pos.showNames()) {
                String label = com.xiaozhi.voice.client.HudLayout.truncate(sp.name());
                gui.drawString(font, label,
                        fx + com.xiaozhi.voice.client.HudLayout.FACE_SIZE
                                + com.xiaozhi.voice.client.HudLayout.NAME_GAP,
                        fy + 4,
                        sp.speaking() ? 0xFF55FF55 : 0xFFAAAAAA);
            }
        }

        // 拖拽时给个提示，避免玩家不知道能拖
        if (pos.isDragging()) {
            gui.drawString(font, "松开保存位置", originX, originY + speakers.size()
                    * com.xiaozhi.voice.client.HudLayout.ROW_HEIGHT + 2, 0xFFFFDD55);
        }
    }

    /** 画玩家头像（脸 + 帽子层）。 */
    private static void drawFace(net.minecraft.client.gui.GuiGraphics gui,
                                 UUID uuid, int x, int y) {
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        var player = level.getPlayerByUUID(uuid);
        if (!(player instanceof net.minecraft.client.player.AbstractClientPlayer clientPlayer)) {
            return;
        }
        // 1.21 起皮肤改成 PlayerSkin record，不再直接暴露纹理路径
        net.minecraft.resources.ResourceLocation skin = clientPlayer.getSkin().texture();
        if (skin == null) {
            return;
        }
        int size = com.xiaozhi.voice.client.HudLayout.FACE_SIZE;
        // 皮肤图 64x64，脸在 (8,8)，帽子层在 (40,8)
        gui.blit(skin, x, y, 8, 8, size, size, 64, 64);
        gui.blit(skin, x, y, 40, 8, size, size, 64, 64);
    }

    /** 拖拽：轮询鼠标左键与光标位置。 */
    private static void handleDrag(com.xiaozhi.voice.client.HudPosition pos,
                                   int originX, int originY,
                                   int screenW, int screenH, int count, String longest) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) {
            // 开着界面时不响应，否则和 GUI 点击打架
            if (pos.isDragging()) {
                pos.endDrag();
                manager.saveHudPosition();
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
            manager.saveHudPosition();
        }
    }

    private static void dispatch(McPacket packet) {
        if (manager == null) {
            return;
        }
        if (packet instanceof WelcomePacket welcome) {
            manager.onWelcome(welcome);
        } else if (packet instanceof SecretPacket secret) {
            manager.onSecret(secret);
        } else if (packet instanceof ConfigPacket config) {
            manager.onConfig(config);
        } else if (packet instanceof ErrorPacket error) {
            manager.onError(error);
        } else if (packet instanceof PlayerStatePacket state) {
            manager.onPlayerState(state);
        }
    }

    // ── ClientEnvironment 实现 ──────────────────────────────

    @Override
    public PlayerView localPlayer() {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p == null) {
            return null;
        }
        return new SimplePlayerView(p.getUUID(), p.position(), p.isSpectator(),
                p.level().dimension().location().toString(), p.getName().getString());
    }

    @Override
    public PlayerView playerById(UUID uuid) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        var p = mc.level.getPlayerByUUID(uuid);
        if (p == null) {
            return null;
        }
        return new SimplePlayerView(p.getUUID(), p.position(), p.isSpectator(),
                p.level().dimension().location().toString(), p.getName().getString());
    }

    @Override
    public void sendToServer(McPacket packet) {
        if (ClientPlayNetworking.canSend(VoicePayload.TYPE)) {
            ClientPlayNetworking.send(new VoicePayload(McCodec.encode(packet)));
        }
    }

    @Override
    public InetSocketAddress mcServerAddress() {
        // 从网络连接直接取远端地址：比读 ServerData 的 ip/port 字段更稳定，
        // 那两个字段在不同版本里名称与可见性变过。
        var conn = Minecraft.getInstance().getConnection();
        if (conn == null) {
            return null;  // 单人游戏或未连接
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

    /**
     * 注册按键绑定。
     *
     * <p>由 {@code FabricVoiceClient} 在客户端初始化时调用（必须在客户端阶段，
     * 服务端没有 KeyMapping）。
     *
     * <p>耳语是独立键位而非「说话 + 修饰键」的组合：玩家可以自由绑到
     * 鼠标侧键或别的键上，比强制组合键灵活。
     */
    public static void registerKeys() {
        keyPushToTalk = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.xiaozhi_voice.push_to_talk",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_V,
                "category.xiaozhi_voice"));
        keyWhisper = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.xiaozhi_voice.whisper",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_LEFT_ALT,
                "category.xiaozhi_voice"));
    }

    @Override
    public java.nio.file.Path configDir() {
        return net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir();
    }

    @Override
    public Vec3 cameraPosition() {
        var cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        var pos = cam.getPosition();
        return new Vec3(pos.x, pos.y, pos.z);
    }

    @Override
    public Vec3 cameraForward() {
        var cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        var f = cam.getLookVector();
        return new Vec3(f.x(), f.y(), f.z());
    }

    @Override
    public Vec3 cameraUp() {
        var cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        var u = cam.getUpVector();
        return new Vec3(u.x(), u.y(), u.z());
    }

    @Override
    public void notifyPlayer(String message) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) {
            p.displayClientMessage(
                    Component.literal("[小智语音] " + message), true);
        }
    }

    @Override
    public void notifyError(String message) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) {
            p.displayClientMessage(
                    Component.literal("[小智语音] " + message)
                            .withStyle(net.minecraft.ChatFormatting.RED), false);
        }
    }

    private static String clientVersion() {
        return "0.1.0";
    }

    /**
     * 简化的玩家视图。
     *
     * <p>客户端拿到的 {@code Player} 与 {@code ServerPlayer} 类型不同，
     * 这里统一转成平台无关的视图。
     */
    private record SimplePlayerView(
            UUID uuid,
            net.minecraft.world.phys.Vec3 mcPos,
            boolean spectator,
            String dimension,
            String name
    ) implements PlayerView {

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
