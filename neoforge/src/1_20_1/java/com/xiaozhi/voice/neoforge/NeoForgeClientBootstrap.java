package com.xiaozhi.voice.neoforge;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.client.ClientEnvironment;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.server.PlayerView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import org.lwjgl.glfw.GLFW;

import java.net.InetSocketAddress;
import java.util.UUID;

/**
 * NeoForge 客户端初始化。
 *
 * <p><b>只在客户端加载</b>：引用了 {@code Minecraft} 等客户端专用类，
 * 专用服务器上加载会 NoClassDefFoundError。
 */
final class NeoNeoForgeClientBootstrap implements ClientEnvironment {

    private static NeoNeoForgeClientBootstrap instance;

    private NeoNeoForgeClientBootstrap() {
    }

    static void init() {
        instance = new NeoNeoForgeClientBootstrap();

        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent e) -> {
            if (e.phase == TickEvent.Phase.END) {
                NeoForgeClient.tick();
            }
        });
        // 用 NeoForge 的客户端连接事件（net.minecraftforge.client.event 包，两版一致）
        MinecraftForge.EVENT_BUS.addListener(
                (net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn e) ->
                        NeoForgeClient.onJoin());
        MinecraftForge.EVENT_BUS.addListener(
                (net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut e) ->
                        NeoForgeClient.onLeave());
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
        NeoNetworking.sendToServer(packet);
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
        NeoForgeClient.notify(message, true);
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
