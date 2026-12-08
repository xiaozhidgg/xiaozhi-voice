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
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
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
 * <p>按键：默认 V 键按住说话，左 Alt + V 耳语。
 * 后续可做成可配置键位（需要注册 KeyMapping）。
 */
public final class FabricClient implements ClientEnvironment {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    private static ClientManager manager;
    private static FabricClient environment;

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
                p.level().dimension().location().toString());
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
                p.level().dimension().location().toString());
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
        return isKeyDown(GLFW.GLFW_KEY_V);
    }

    @Override
    public boolean isWhisperDown() {
        return isKeyDown(GLFW.GLFW_KEY_V) && isKeyDown(GLFW.GLFW_KEY_LEFT_ALT);
    }

    private static boolean isKeyDown(int key) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getWindow() == null) {
            return false;
        }
        long handle = mc.getWindow().getWindow();
        return GLFW.glfwGetKey(handle, key) == GLFW.GLFW_PRESS;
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
            String dimension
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
    }
}
