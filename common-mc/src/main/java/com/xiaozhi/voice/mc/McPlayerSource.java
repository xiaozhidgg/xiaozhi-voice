package com.xiaozhi.voice.mc;

import com.xiaozhi.voice.server.PlayerSource;
import com.xiaozhi.voice.server.PlayerView;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 用 Minecraft 的玩家列表实现 {@link PlayerSource}。
 *
 * <p>注意 {@code Vec3} 有两个同名类：Minecraft 的
 * {@code net.minecraft.world.phys.Vec3} 和本项目的
 * {@code com.xiaozhi.voice.audio.spatial.Vec3}。
 * 这里显式转换，避免混淆。
 */
public class McPlayerSource implements PlayerSource {

    private final Supplier<MinecraftServer> serverSupplier;

    public McPlayerSource(Supplier<MinecraftServer> serverSupplier) {
        this.serverSupplier = serverSupplier;
    }

    @Override
    public Collection<PlayerView> onlinePlayers() {
        MinecraftServer server = serverSupplier.get();
        if (server == null) {
            return List.of();
        }
        List<PlayerView> out = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            out.add(new McPlayerView(p));
        }
        return out;
    }

    @Override
    public PlayerView byId(UUID uuid) {
        MinecraftServer server = serverSupplier.get();
        if (server == null) {
            return null;
        }
        ServerPlayer p = server.getPlayerList().getPlayer(uuid);
        return p == null ? null : new McPlayerView(p);
    }

    /** 单个玩家的适配器。 */
    public record McPlayerView(ServerPlayer player) implements PlayerView {

        @Override
        public UUID uuid() {
            return player.getUUID();
        }

        @Override
        public com.xiaozhi.voice.audio.spatial.Vec3 position() {
            net.minecraft.world.phys.Vec3 pos = player.position();
            return new com.xiaozhi.voice.audio.spatial.Vec3(pos.x, pos.y, pos.z);
        }

        @Override
        public boolean isSpectator() {
            return player.isSpectator();
        }

        @Override
        public boolean isOnline() {
            // 断开中的玩家 connection 会被标记，这里用 isRemoved 判断
            return !player.isRemoved() && player.connection != null;
        }

        @Override
        public String dimension() {
            return player.level().dimension().location().toString();
        }
    }
}
