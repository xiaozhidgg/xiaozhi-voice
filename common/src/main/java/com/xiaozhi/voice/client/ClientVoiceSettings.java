package com.xiaozhi.voice.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Consumer;

/** Local preferences only. All writes are from the Minecraft client thread. */
public final class ClientVoiceSettings {
    public static final int DEFAULT_VOLUME = 100;
    public static final int MAX_VOLUME = 150;
    private static final String FILE = "xiaozhi-voice-client.properties";
    private static final String MODE = "voice.activationMode";
    private static final String DEBUG = "voice.debug";
    private static final String MASTER = "voice.masterVolume";
    private static final String INPUT = "voice.microphoneVolume";
    private static final String THRESHOLD = "voice.activationThresholdDb";
    private static final String PLAYER = "voice.playerVolume.";
    public enum Activation { SERVER_DEFAULT, PUSH_TO_TALK, VOICE_ACTIVITY }

    private final Map<UUID, Integer> players = new HashMap<>();
    private Activation activation = Activation.SERVER_DEFAULT;
    private boolean debug, dirty;
    private int master = DEFAULT_VOLUME;
    private int input = DEFAULT_VOLUME;
    private int thresholdDb;

    static Properties read(Path path) throws IOException {
        Properties props = new Properties();
        Path file = path.resolve(FILE);
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) { props.load(in); }
            catch (IllegalArgumentException e) { throw new IOException("Invalid client properties", e); }
        }
        return props;
    }

    static void update(Path path, Consumer<Properties> change) throws IOException {
        Properties props = read(path);
        change.accept(props);
        Files.createDirectories(path);
        Path temp = Files.createTempFile(path, ".xiaozhi-client-", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(temp)) { props.store(out, "xiaozhi-voice client settings"); }
            Path file = path.resolve(FILE);
            try { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    public void load(Path path) throws IOException {
        if (path == null) return;
        Properties p = read(path);
        try { activation = Activation.valueOf(p.getProperty(MODE, "SERVER_DEFAULT").trim()); }
        catch (IllegalArgumentException ignored) { activation = Activation.SERVER_DEFAULT; }
        debug = Boolean.parseBoolean(p.getProperty(DEBUG, "false").trim());
        master = parseVolume(p.getProperty(MASTER));
        input = parseVolume(p.getProperty(INPUT));
        try { thresholdDb = normalizeThreshold(Integer.parseInt(p.getProperty(THRESHOLD, "0").trim())); }
        catch (NumberFormatException ignored) { thresholdDb = 0; }
        players.clear();
        for (String key : p.stringPropertyNames()) {
            if (!key.startsWith(PLAYER)) continue;
            try {
                UUID id = UUID.fromString(key.substring(PLAYER.length()));
                int value = parseVolume(p.getProperty(key));
                if (value != DEFAULT_VOLUME) players.put(id, value);
            } catch (IllegalArgumentException ignored) { }
        }
        dirty = false;
    }

    public boolean save(Path path) throws IOException {
        if (!dirty || path == null) return false;
        update(path, p -> {
            p.setProperty(MODE, activation.name());
            p.setProperty(DEBUG, Boolean.toString(debug));
            p.setProperty(MASTER, Integer.toString(master));
            p.setProperty(INPUT, Integer.toString(input));
            p.setProperty(THRESHOLD, Integer.toString(thresholdDb));
            p.stringPropertyNames().stream().filter(k -> k.startsWith(PLAYER)).forEach(p::remove);
            players.forEach((id, value) -> p.setProperty(PLAYER + id, Integer.toString(value)));
        });
        dirty = false;
        return true;
    }

    private static int parseVolume(String raw) {
        try { return clamp(Integer.parseInt(raw == null ? "" : raw.trim())); }
        catch (NumberFormatException ignored) { return DEFAULT_VOLUME; }
    }

    public static int clamp(int value) { return Math.max(0, Math.min(MAX_VOLUME, value)); }
    public Activation activation() { return activation; }
    public boolean debug() { return debug; }
    public int masterVolume() { return master; }
    public int microphoneVolume() { return input; }
    public int activationThresholdDb() { return thresholdDb; }
    private static int normalizeThreshold(int db) { return db == 0 ? 0 : Math.max(-60, Math.min(-12, db)); }
    public void setActivationThresholdDb(int db) {
        int next = normalizeThreshold(db);
        if (thresholdDb != next) { thresholdDb = next; dirty = true; }
    }
    public int playerVolume(UUID player) { return players.getOrDefault(player, DEFAULT_VOLUME); }
    public float playbackMultiplier(UUID player) { return master * playerVolume(player) / 10_000.0f; }
    public String effectiveMode(String serverDefault) {
        if (activation != Activation.SERVER_DEFAULT) return activation.name();
        return "VOICE_ACTIVITY".equalsIgnoreCase(serverDefault) ? "VOICE_ACTIVITY" : "PUSH_TO_TALK";
    }
    public void setActivation(Activation next) { if (activation != next) { activation = next; dirty = true; } }
    public void setDebug(boolean next) { if (debug != next) { debug = next; dirty = true; } }
    public void setMasterVolume(int value) {
        int next = clamp(value);
        if (master != next) { master = next; dirty = true; }
    }
    public void setMicrophoneVolume(int value) {
        int next = clamp(value);
        if (input != next) { input = next; dirty = true; }
    }
    public void setPlayerVolume(UUID player, int value) {
        int next = clamp(value);
        if (playerVolume(player) == next) return;
        if (next == DEFAULT_VOLUME) players.remove(player); else players.put(player, next);
        dirty = true;
    }
}
