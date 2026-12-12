package com.xiaozhi.voice.protocol.config;

import com.xiaozhi.voice.protocol.data.ApplyMode;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 配置存储与热重载测试。 */
class ConfigStoreTest {

    @TempDir
    Path tempDir;

    // ── 默认值 ──────────────────────────────────────────────

    @Test
    void startsWithDefaults() {
        ConfigStore store = new ConfigStore();
        assertEquals(24454, store.getInt(ConfigKey.PORT));
        assertEquals(48.0, store.getDouble(ConfigKey.MAX_VOICE_DISTANCE));
        assertTrue(store.getBoolean(ConfigKey.ENABLE_GROUPS));
        assertFalse(store.getBoolean(ConfigKey.FORCE_VOICE_CHAT));
        assertFalse(store.getBoolean(ConfigKey.ALLOW_RECORDING));
    }

    @Test
    void resetToDefaultsClearsChanges() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.PORT, 25565);
        store.resetToDefaults();
        assertEquals(24454, store.getInt(ConfigKey.PORT));
    }

    // ── 读写 ────────────────────────────────────────────────

    @Test
    void setAndGetRoundTrip() {
        ConfigStore store = new ConfigStore();
        assertTrue(store.set(ConfigKey.PORT, 25565));
        assertEquals(25565, store.getInt(ConfigKey.PORT));
    }

    @Test
    void setSameValueReturnsFalse() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.MAX_VOICE_DISTANCE, 64.0);
        assertFalse(store.set(ConfigKey.MAX_VOICE_DISTANCE, 64.0),
                "值未变化时不应报告为已变更");
    }

    @Test
    void setInvalidValueThrows() {
        ConfigStore store = new ConfigStore();
        assertThrows(IllegalArgumentException.class,
                () -> store.set(ConfigKey.PORT, 99999));
        // 校验失败后原值不变
        assertEquals(24454, store.getInt(ConfigKey.PORT));
    }

    @Test
    void resetSingleKey() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.WHISPER_DISTANCE, 10.0);
        assertTrue(store.reset(ConfigKey.WHISPER_DISTANCE));
        assertEquals(24.0, store.getDouble(ConfigKey.WHISPER_DISTANCE));
    }

    // ── 监听器 ──────────────────────────────────────────────

    @Test
    void listenerFiresOnChange() {
        ConfigStore store = new ConfigStore();
        List<String> fired = new ArrayList<>();
        store.addListener((key, oldV, newV) ->
                fired.add(key.key() + ":" + oldV + "->" + newV));

        store.set(ConfigKey.MAX_VOICE_DISTANCE, 64.0);
        assertEquals(1, fired.size());
        assertEquals("max_voice_distance:48.0->64.0", fired.get(0));
    }

    @Test
    void listenerDoesNotFireWhenUnchanged() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.MAX_VOICE_DISTANCE, 64.0);

        List<String> fired = new ArrayList<>();
        store.addListener((k, o, n) -> fired.add(k.key()));
        store.set(ConfigKey.MAX_VOICE_DISTANCE, 64.0);

        assertTrue(fired.isEmpty(), "值没变不该触发推送");
    }

    @Test
    void listenerExceptionDoesNotBreakOthers() {
        ConfigStore store = new ConfigStore();
        List<String> fired = new ArrayList<>();

        store.addListener((k, o, n) -> {
            throw new RuntimeException("故意抛异常");
        });
        store.addListener((k, o, n) -> fired.add(k.key()));

        store.set(ConfigKey.PORT, 25566);
        assertEquals(List.of("port"), fired, "前一个监听器抛异常不应影响后一个");
    }

    @Test
    void removedListenerStopsFiring() {
        ConfigStore store = new ConfigStore();
        List<String> fired = new ArrayList<>();
        ConfigStore.ChangeListener l = (k, o, n) -> fired.add(k.key());

        store.addListener(l);
        store.set(ConfigKey.PORT, 25566);
        store.removeListener(l);
        store.set(ConfigKey.PORT, 25567);

        assertEquals(1, fired.size());
    }

    // ── 文件读写 ────────────────────────────────────────────

    @Test
    void saveCreatesFileWithDefaults() throws IOException {
        ConfigStore store = new ConfigStore();
        Path file = tempDir.resolve("config/xiaozhi-voice.toml");

        store.load(file);

        assertTrue(Files.exists(file), "文件不存在时应生成默认配置");
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(content.contains("port = 24454"));
        assertTrue(content.contains("# xiaozhi-voice 服务端配置"));
    }

    @Test
    void saveAndReloadPreservesValues() throws IOException {
        ConfigStore store = new ConfigStore();
        Path file = tempDir.resolve("config.toml");
        store.load(file);

        store.set(ConfigKey.PORT, 25565);
        store.set(ConfigKey.MAX_VOICE_DISTANCE, 64.0);
        store.set(ConfigKey.CODEC, "AUDIO");
        store.set(ConfigKey.ENABLE_GROUPS, false);
        store.set(ConfigKey.VOICE_HOST, "play.example.com");
        store.save();

        ConfigStore loaded = new ConfigStore();
        loaded.load(file);

        assertEquals(25565, loaded.getInt(ConfigKey.PORT));
        assertEquals(64.0, loaded.getDouble(ConfigKey.MAX_VOICE_DISTANCE));
        assertEquals("AUDIO", loaded.getString(ConfigKey.CODEC));
        assertFalse(loaded.getBoolean(ConfigKey.ENABLE_GROUPS));
        assertEquals("play.example.com", loaded.getString(ConfigKey.VOICE_HOST));
    }

    @Test
    void reloadPicksUpManualFileEdit() throws IOException {
        // 这是"热重载"的核心场景：用户直接改文件，然后调用 reload
        ConfigStore store = new ConfigStore();
        Path file = tempDir.resolve("config.toml");
        store.load(file);

        String content = Files.readString(file, StandardCharsets.UTF_8)
                .replace("max_voice_distance = 48.0", "max_voice_distance = 96.0");
        Files.writeString(file, content, StandardCharsets.UTF_8);

        store.reload();

        assertEquals(96.0, store.getDouble(ConfigKey.MAX_VOICE_DISTANCE),
                "reload 后应读到文件中的新值");
    }

    @Test
    void invalidValueInFileFallsBackToDefault() throws IOException {
        Path file = tempDir.resolve("config.toml");
        Files.writeString(file,
                "port = 99999\n" +          // 超出范围
                "max_voice_distance = 64.0\n",
                StandardCharsets.UTF_8);

        ConfigStore store = new ConfigStore();
        store.load(file);

        assertEquals(24454, store.getInt(ConfigKey.PORT), "非法值应回退到默认");
        assertEquals(64.0, store.getDouble(ConfigKey.MAX_VOICE_DISTANCE), "合法值应正常加载");
    }

    @Test
    void unknownKeyInFileIsIgnored() throws IOException {
        Path file = tempDir.resolve("config.toml");
        Files.writeString(file,
                "nonexistent_option = 42\nport = 25565\n",
                StandardCharsets.UTF_8);

        ConfigStore store = new ConfigStore();
        store.load(file);

        assertEquals(25565, store.getInt(ConfigKey.PORT), "未知项不应影响合法项");
    }

    @Test
    void commentsAndBlankLinesAreSkipped() throws IOException {
        Path file = tempDir.resolve("config.toml");
        Files.writeString(file,
                "# 这是注释\n\n   \nport = 25565  # 行尾注释\nmax_voice_distance = 32.5\n",
                StandardCharsets.UTF_8);

        ConfigStore store = new ConfigStore();
        store.load(file);

        assertEquals(25565, store.getInt(ConfigKey.PORT));
        assertEquals(32.5, store.getDouble(ConfigKey.MAX_VOICE_DISTANCE));
    }

    @Test
    void quotedStringPreservesSpaces() throws IOException {
        Path file = tempDir.resolve("config.toml");
        Files.writeString(file, "bind_address = \"my host.com\"\n", StandardCharsets.UTF_8);

        ConfigStore store = new ConfigStore();
        store.load(file);

        assertEquals("my host.com", store.getString(ConfigKey.BIND_ADDRESS));
    }

    @Test
    void voiceHostRejectsBarePortsButAcceptsIpv4AndIpv6() {
        var store = new ConfigStore();
        assertThrows(IllegalArgumentException.class, () -> store.set(ConfigKey.VOICE_HOST, "63102"));
        assertThrows(IllegalArgumentException.class, () -> store.set(ConfigKey.VOICE_HOST, "srv.example:63102"));
        store.set(ConfigKey.VOICE_HOST, "192.168.1.123");
        assertEquals("192.168.1.123", store.getString(ConfigKey.VOICE_HOST));
        store.set(ConfigKey.VOICE_HOST, "2606:4700::1111");
        assertEquals("2606:4700::1111", store.getString(ConfigKey.VOICE_HOST));
    }

    @Test
    void integerWrittenForDoubleKeyReadsBackAsDouble() throws IOException {
        // 用户手写 48 而非 48.0，应能正常读成 double
        Path file = tempDir.resolve("config.toml");
        Files.writeString(file, "max_voice_distance = 48\n", StandardCharsets.UTF_8);

        ConfigStore store = new ConfigStore();
        store.load(file);

        assertEquals(48.0, store.getDouble(ConfigKey.MAX_VOICE_DISTANCE));
    }

    // ── 快照 ────────────────────────────────────────────────

    @Test
    void snapshotReflectsCurrentValues() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.MAX_VOICE_DISTANCE, 64.0);
        store.set(ConfigKey.CODEC, "AUDIO");
        store.set(ConfigKey.ENABLE_GROUPS, false);

        ConfigSnapshot snap = store.toSnapshot(7);

        assertEquals(7, snap.protocolVersion());
        assertEquals(64.0, snap.maxVoiceDistance());
        assertEquals("AUDIO", snap.codec());
        assertFalse(snap.enableGroups());
        assertEquals(24454, snap.voicePort());
    }

    @Test
    void publicVoiceEndpointDoesNotChangeListenerOrWireFormat() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.PORT, 63102);
        assertEquals(63102, store.advertisedVoicePort(63102));
        store.set(ConfigKey.PORT, 63103); // 已保存但还未重启。
        assertEquals(63102, store.toSnapshot(2, 63102).voicePort());
        store.set(ConfigKey.VOICE_HOST, "voice.example.com");
        store.set(ConfigKey.VOICE_PUBLIC_PORT, 39260);
        ConfigSnapshot snapshot = store.toSnapshot(2, 63102);
        assertEquals(39260, store.advertisedVoicePort(63102));
        assertEquals(39260, snapshot.voicePort());
        assertEquals("voice.example.com", snapshot.voiceHost());
        assertEquals(63103, store.getInt(ConfigKey.PORT));
        store.set(ConfigKey.VOICE_PUBLIC_PORT, 0);
        assertEquals(63102, store.toSnapshot(2, 63102).voicePort());
    }

    @Test
    void snapshotEffectiveBroadcastRange() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.MAX_VOICE_DISTANCE, 64.0);

        // broadcast_range 默认 -1，应跟随最大距离
        assertEquals(64.0, store.toSnapshot(1).effectiveBroadcastRange());

        store.set(ConfigKey.BROADCAST_RANGE, 32.0);
        assertEquals(32.0, store.toSnapshot(1).effectiveBroadcastRange());
        store.set(ConfigKey.BROADCAST_RANGE, 200.0);
        assertEquals(64.0, store.toSnapshot(1).effectiveBroadcastRange());
        store.set(ConfigKey.BROADCAST_RANGE, 0.0);
        assertEquals(0.0, store.toSnapshot(1).effectiveBroadcastRange());
    }

    @Test
    void snapshotSurvivesEncodeDecode() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.PORT, 25565);
        store.set(ConfigKey.VOICE_HOST, "host.example.com");
        store.set(ConfigKey.MAX_VOICE_DISTANCE, 64.0);

        ConfigSnapshot original = store.toSnapshot(1);
        com.xiaozhi.voice.protocol.PacketBuffer buf =
                new com.xiaozhi.voice.protocol.PacketBuffer();
        original.encode(buf);

        ConfigSnapshot decoded = ConfigSnapshot.decode(
                com.xiaozhi.voice.protocol.PacketBuffer.wrap(buf.toByteArray()));

        assertEquals(original, decoded);
    }

    // ── 生效方式筛选 ────────────────────────────────────────

    @Test
    void keysWithModeFiltersCorrectly() {
        ConfigStore store = new ConfigStore();

        List<ConfigKey> restart = store.keysWithMode(ApplyMode.RESTART);
        List<ConfigKey> push = store.keysWithMode(ApplyMode.PUSH);

        assertTrue(restart.contains(ConfigKey.PORT));
        assertTrue(push.contains(ConfigKey.MTU_SIZE));
        assertTrue(restart.stream().noneMatch(k -> k.applyMode() != ApplyMode.RESTART));
        assertTrue(push.stream().noneMatch(k -> k.applyMode() != ApplyMode.PUSH));
    }

    @Test
    void everyKeyBelongsToExactlyOneMode() {
        ConfigStore store = new ConfigStore();
        int total = 0;
        for (ApplyMode mode : ApplyMode.values()) {
            total += store.keysWithMode(mode).size();
        }
        assertEquals(ConfigKey.values().length, total);
    }

    @Test
    void saveWithoutPathThrows() {
        ConfigStore store = new ConfigStore();
        assertThrows(IOException.class, store::save);
    }

    @Test
    void filePathIsRemembered() throws IOException {
        ConfigStore store = new ConfigStore();
        Path file = tempDir.resolve("c.toml");
        store.load(file);
        assertNotNull(store.filePath());
        assertEquals(file, store.filePath());
    }
}
