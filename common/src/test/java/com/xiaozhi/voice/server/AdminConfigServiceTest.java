package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket.Action;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket.Request;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket.Response;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AdminConfigServiceTest {
    @TempDir Path tmp;

    @Test
    void cleanlyDeniesNonOpReadAndWrite() {
        ConfigStore store = new ConfigStore();
        AtomicInteger pushes = new AtomicInteger();
        var admin = new AdminConfigService(store, pushes::incrementAndGet);
        Response read = admin.handle(false, new Request(7, Action.READ, "", ""));
        assertEquals(7, read.requestId());
        assertFalse(read.error().isEmpty());
        assertTrue(read.values().isEmpty());
        Response write = admin.handle(false, new Request(8, Action.SET, "codec", "AUDIO"));
        assertFalse(write.error().isEmpty());
        assertTrue(write.values().isEmpty());
        assertEquals("VOIP", store.getString(ConfigKey.CODEC));
        assertEquals(0, pushes.get());
    }

    @Test
    void editAndResetPersistWithCorrectPushBehavior() throws IOException {
        ConfigStore store = new ConfigStore();
        Path file = tmp.resolve("server.toml");
        store.load(file);
        AtomicInteger pushes = new AtomicInteger();
        var admin = new AdminConfigService(store, pushes::incrementAndGet);
        Response read = roundTrip(admin.handle(true, roundTrip(new Request(1, Action.READ, "", ""))));
        assertEquals(ConfigKey.values().length, read.values().size());
        assertEquals("", read.values().get("bind_address"));
        assertEquals("", admin.handle(true, new Request(2, Action.SET, "port", "25565")).error());
        assertEquals(24454, store.toSnapshot(Protocol.VERSION, 24454).voicePort());
        assertEquals("25565", store.getString(ConfigKey.PORT));
        assertEquals("", admin.handle(true, new Request(3, Action.SET, "max_group_size", "32")).error());
        assertEquals(0, pushes.get());
        assertEquals("", admin.handle(true, new Request(4, Action.SET, "codec", "AUDIO")).error());
        assertEquals(1, pushes.get());
        assertFalse(admin.set(ConfigKey.CODEC, "AUDIO"));
        assertEquals(1, pushes.get());
        assertEquals("", admin.handle(true, new Request(5, Action.RESET, "codec", "")).error());
        assertEquals(2, pushes.get());
        assertEquals("VOIP", store.getString(ConfigKey.CODEC));
        ConfigStore reloaded = new ConfigStore();
        reloaded.load(file);
        assertEquals(25565, reloaded.getInt(ConfigKey.PORT));
        assertEquals(32, reloaded.getInt(ConfigKey.MAX_GROUP_SIZE));
    }

    @Test
    void keepAliveAndGroupsPushOnlyChangedSnapshots() throws IOException {
        ConfigStore store = new ConfigStore();
        store.load(tmp.resolve("server.toml"));
        var sent = new java.util.ArrayList<com.xiaozhi.voice.protocol.data.ConfigSnapshot>();
        var admin = new AdminConfigService(store, () -> sent.add(store.toSnapshot(Protocol.VERSION)));
        assertTrue(admin.set(ConfigKey.KEEP_ALIVE, "200"));
        assertFalse(admin.set(ConfigKey.KEEP_ALIVE, "200"));
        assertTrue(admin.set(ConfigKey.ENABLE_GROUPS, "false"));
        assertTrue(admin.reset(ConfigKey.KEEP_ALIVE));
        assertEquals(3, sent.size());
        assertEquals(200, sent.get(0).keepAlive());
        assertFalse(sent.get(1).enableGroups());
        assertEquals(Protocol.DEFAULT_KEEP_ALIVE, sent.get(2).keepAlive());
    }

    @Test
    void serverIpPolicyIsOpOnlyAndPushesWithoutChangingUdpPort() throws IOException {
        var store=new ConfigStore();
        var file=tmp.resolve("server.toml");store.load(file);
        var pushes=new AtomicInteger();var admin=new AdminConfigService(store,pushes::incrementAndGet);
        assertEquals("",store.getString(ConfigKey.VOICE_HOST));
        var initial=store.toSnapshot(Protocol.VERSION,63102);
        byte[] legacy=McCodec.encode(new com.xiaozhi.voice.protocol.packet.ConfigPacket(initial));
        var req=new Request(20,Action.SET,"voice_auto_detect_on_failure","true");
        assertFalse(admin.handle(false,req).error().isEmpty());
        assertEquals(0,pushes.get());
        assertEquals("",admin.handle(true,req).error());
        assertEquals(1,pushes.get());
        var active=store.toSnapshot(Protocol.VERSION,63102);
        assertEquals(63102,active.voicePort());
        assertEquals("",active.voiceHost());
        assertTrue(active.voiceAutoDetectOnFailure());
        var jar=new ConfigStore();jar.load(file);
        assertTrue(jar.getBoolean(ConfigKey.VOICE_AUTO_DETECT_ON_FAILURE));
        byte[] extended=McCodec.encode(new com.xiaozhi.voice.protocol.packet.ConfigPacket(active));
        assertArrayEquals(legacy,java.util.Arrays.copyOf(extended,extended.length-1));
        assertEquals(active,((com.xiaozhi.voice.protocol.packet.ConfigPacket)McCodec.decode(extended)).snapshot());
        assertFalse(((com.xiaozhi.voice.protocol.packet.ConfigPacket)McCodec.decode(legacy)).snapshot().voiceAutoDetectOnFailure());
    }

    @Test
    void invalidAndUnpersistableChangesDoNotAlterLiveState() throws IOException {
        ConfigStore store = new ConfigStore();
        Path file = tmp.resolve("server.toml");
        store.load(file);
        AtomicInteger pushes = new AtomicInteger();
        var admin = new AdminConfigService(store, pushes::incrementAndGet);
        for (String bad : new String[]{"0", "NaN", "Infinity", "nope"}) {
            var result = admin.handle(true, new Request(1, Action.SET, "max_voice_distance", bad));
            assertFalse(result.error().isEmpty(), bad);
        }
        assertEquals(48.0, store.getDouble(ConfigKey.MAX_VOICE_DISTANCE));
        // 用非空目录占住目的文件名，让替换失败，同时保留父目录可写。
        Files.delete(file);
        Files.createDirectory(file);
        Files.writeString(file.resolve("retain"), "keep");
        var failed = admin.handle(true, new Request(2, Action.SET, "codec", "AUDIO"));
        assertFalse(failed.error().isEmpty());
        assertEquals("VOIP", store.getString(ConfigKey.CODEC));
        assertEquals(0, pushes.get());
    }

    @Test
    void welcomeCapabilityIsOptionalAndLegacyPrefixIsUnchanged() {
        var old = new WelcomePacket(2, 24454, "", false);
        var current = new WelcomePacket(2, 24454, "", false, true);
        assertEquals(old, McCodec.decode(McCodec.encode(old)));
        assertEquals(current, McCodec.decode(McCodec.encode(current)));
        var legacy = PacketBuffer.wrap(McCodec.encode(current));
        assertEquals("welcome", legacy.readString());
        assertEquals(2, legacy.readVarInt());
        assertEquals(24454, legacy.readVarInt());
        assertEquals("", legacy.readString());
        assertFalse(legacy.readBoolean());
        assertEquals(1, legacy.readableBytes());
    }

    private static Request roundTrip(Request request) {
        return (Request) McCodec.decode(McCodec.encode(request));
    }

    private static Response roundTrip(Response response) {
        return (Response) McCodec.decode(McCodec.encode(response));
    }
}
