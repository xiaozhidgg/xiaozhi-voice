package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.client.ClientEnvironment;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.server.PlayerView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ClientTickEvent;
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
        MinecraftForge.EVENT_BUS.addListener((ClientTickEvent e) -> {
            if (e.phase == net.minecraftforge.event.TickEvent.Phase.END) {
                ForgeClient121.tick();
            }
        });
    }

    static ClientManager createManager(UUID playerId) {
        return new ClientManager(instance, playerId);
    }

    // ── ClientEnvironment ──────────────────────────────────

    @Override
    public PlayerView localPlayer() {
        LocalPlayer p = Minecraft.getInstance().player;
        return p == null ? null : new SimpleView(p.getUUID(), p.position(),
                p.isSpectator(), p.level().dimension().location().toString());
    }

    @Override
    public PlayerView playerById(UUID uuid) {
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return null;
        }
        var p = level.getPlayerByUUID(uuid);
        return p == null ? null : new SimpleView(p.getUUID(), p.position(),
                p.isSpectator(), p.level().dimension().location().toString());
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
        return keyDown(GLFW.GLFW_KEY_V);
    }

    @Override
    public boolean isWhisperDown() {
        return keyDown(GLFW.GLFW_KEY_V) && keyDown(GLFW.GLFW_KEY_LEFT_ALT);
    }

    private static boolean keyDown(int key) {
        Minecraft mc = Minecraft.getInstance();
        return mc.getWindow() != null
                && GLFW.glfwGetKey(mc.getWindow().getWindow(), key) == GLFW.GLFW_PRESS;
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
                    Component.literal("[小智语音] " + message)
                            .withStyle(net.minecraft.ChatFormatting.RED), false);
        }
    }

    /** 简化的玩家视图。 */
    private record SimpleView(UUID uuid, net.minecraft.world.phys.Vec3 mcPos,
                              boolean spectator, String dimension) implements PlayerView {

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
