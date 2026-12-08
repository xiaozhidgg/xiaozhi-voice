package com.xiaozhi.voice.server;

import com.xiaozhi.voice.audio.spatial.Vec3;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 测试用的在线玩家集合。 */
class TestPlayerSource implements PlayerSource {

    /** 可变玩家，便于测试中移动位置。 */
    static final class MutablePlayer implements PlayerView {
        private final UUID uuid;
        private Vec3 pos;
        private boolean spectator;
        private boolean online = true;
        private String dimension;

        MutablePlayer(UUID uuid, Vec3 pos, String dimension) {
            this.uuid = uuid;
            this.pos = pos;
            this.dimension = dimension;
        }

        @Override
        public UUID uuid() {
            return uuid;
        }

        @Override
        public Vec3 position() {
            return pos;
        }

        @Override
        public boolean isSpectator() {
            return spectator;
        }

        @Override
        public boolean isOnline() {
            return online;
        }

        @Override
        public String dimension() {
            return dimension;
        }

        void moveTo(Vec3 p) {
            this.pos = p;
        }

        void setSpectator(boolean v) {
            this.spectator = v;
        }

        void setOnline(boolean v) {
            this.online = v;
        }
    }

    private final Map<UUID, MutablePlayer> players = new ConcurrentHashMap<>();

    MutablePlayer add(UUID id, double x, double y, double z) {
        return add(id, x, y, z, "minecraft:overworld");
    }

    MutablePlayer add(UUID id, double x, double y, double z, String dim) {
        MutablePlayer p = new MutablePlayer(id, new Vec3(x, y, z), dim);
        players.put(id, p);
        return p;
    }

    void remove(UUID id) {
        players.remove(id);
    }

    @Override
    public Collection<PlayerView> onlinePlayers() {
        return List.copyOf(players.values());
    }

    @Override
    public PlayerView byId(UUID uuid) {
        return players.get(uuid);
    }
}
