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
    private static final String PANEL_OPACITY = "ui.panelOpacity";
    private static final String PLAYER = "voice.playerVolume.";
    private static final String MUTED = "voice.playerMuted.";
    private final java.util.Set<UUID> muted = new java.util.HashSet<>();
    private String inputDevice = "", outputDevice = "";
    public enum Activation { SERVER_DEFAULT, PUSH_TO_TALK, VOICE_ACTIVITY }

    private final Map<UUID, Integer> players = new HashMap<>();
    private final com.xiaozhi.voice.client.caption.CaptionSettings captions = new com.xiaozhi.voice.client.caption.CaptionSettings();
    private Activation activation = Activation.SERVER_DEFAULT;
    private boolean debug, dirty;
    private int master = DEFAULT_VOLUME;
    private int input = DEFAULT_VOLUME;
    private int thresholdDb;
    private int panelOpacity = 100;
    private boolean noiseSuppression = true;
    private boolean aiNoiseSuppression;
    private int noiseStrength = 100;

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
        captions.read(p);
        try { activation = Activation.valueOf(p.getProperty(MODE, "SERVER_DEFAULT").trim()); }
        catch (IllegalArgumentException ignored) { activation = Activation.SERVER_DEFAULT; }
        debug = Boolean.parseBoolean(p.getProperty(DEBUG, "false").trim());
        master = parseVolume(p.getProperty(MASTER));
        input = parseVolume(p.getProperty(INPUT));
        noiseSuppression = Boolean.parseBoolean(p.getProperty("voice.noiseSuppression","true"));
        aiNoiseSuppression = Boolean.parseBoolean(p.getProperty("voice.aiNoiseSuppression", "false").trim());
        try { noiseStrength=clampOpacity(Integer.parseInt(p.getProperty("voice.noiseStrength","100").trim())); }
        catch (NumberFormatException e) { noiseStrength=100; }
        try { panelOpacity = clampOpacity(Integer.parseInt(p.getProperty(PANEL_OPACITY, "100").trim())); }
        catch (NumberFormatException ignored) { panelOpacity = 100; }
        try { thresholdDb = normalizeThreshold(Integer.parseInt(p.getProperty(THRESHOLD, "0").trim())); }
        catch (NumberFormatException ignored) { thresholdDb = 0; }
        inputDevice = p.getProperty("voice.inputDevice", "");
        outputDevice = p.getProperty("voice.outputDevice", "");
        players.clear();
        muted.clear();
        for (String key : p.stringPropertyNames()) if (key.startsWith(MUTED) && Boolean.parseBoolean(p.getProperty(key))) {
            try { muted.add(UUID.fromString(key.substring(MUTED.length()))); }
            catch (IllegalArgumentException ignored) { }
        }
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
            captions.write(p);
            p.setProperty(MODE, activation.name());
            p.setProperty(DEBUG, Boolean.toString(debug));
            p.setProperty(MASTER, Integer.toString(master));
            p.setProperty(INPUT, Integer.toString(input));
            p.setProperty("voice.noiseSuppression", Boolean.toString(noiseSuppression));
            p.setProperty("voice.aiNoiseSuppression", Boolean.toString(aiNoiseSuppression));
            p.setProperty("voice.noiseStrength", Integer.toString(noiseStrength));
            p.setProperty(THRESHOLD, Integer.toString(thresholdDb));
            p.setProperty(PANEL_OPACITY, Integer.toString(panelOpacity));
            p.stringPropertyNames().stream().filter(k -> k.startsWith(PLAYER)).forEach(p::remove);
            players.forEach((id, value) -> p.setProperty(PLAYER + id, Integer.toString(value)));
            p.stringPropertyNames().stream().filter(k -> k.startsWith(MUTED)).forEach(p::remove);
            muted.forEach(id -> p.setProperty(MUTED + id, "true"));
            p.setProperty("voice.inputDevice", inputDevice);
            p.setProperty("voice.outputDevice", outputDevice);
            // Ignore the temporary client-only settings from earlier test builds.
            p.remove("voice.hostOverride");
            p.remove("voice.autoDetectOnFailure");
        });
        dirty = false;
        return true;
    }

    private static int parseVolume(String raw) {
        try { return clamp(Integer.parseInt(raw == null ? "" : raw.trim())); }
        catch (NumberFormatException ignored) { return DEFAULT_VOLUME; }
    }

    public static int clamp(int value) { return Math.max(0, Math.min(MAX_VOLUME, value)); }
    public com.xiaozhi.voice.client.caption.CaptionSettings captions() { return captions; }
    public void markCaptionsDirty() { dirty = true; }
    public String inputDevice() { return inputDevice; }
    public String outputDevice() { return outputDevice; }
    public void setInputDevice(String name) { if (!inputDevice.equals(name)) { inputDevice = name; dirty = true; } }
    public void setOutputDevice(String name) { if (!outputDevice.equals(name)) { outputDevice = name; dirty = true; } }
    public boolean isMuted(UUID player) { return muted.contains(player); }
    public void setMuted(UUID player, boolean value) { if (value ? muted.add(player) : muted.remove(player)) dirty = true; }
    public Activation activation() { return activation; }
    public boolean debug() { return debug; }
    public int masterVolume() { return master; }
    public int microphoneVolume() { return input; }
    public boolean noiseSuppression() { return noiseSuppression; }
    public boolean aiNoiseSuppression() { return aiNoiseSuppression; }
    public void setAiNoiseSuppression(boolean enabled) {
        if (aiNoiseSuppression != enabled) {
            aiNoiseSuppression = enabled;
            dirty = true;
        }
    }
    public int noiseStrength() { return noiseStrength; }
    public int effectiveNoiseStrength() { return noiseSuppression ? noiseStrength : 0; }
    public void setNoiseSuppression(boolean enabled,int strength) {
        noiseSuppression=enabled;noiseStrength=clampOpacity(strength);dirty=true;
    }
    public int panelOpacity() { return panelOpacity; }
    private static int clampOpacity(int value) { return Math.max(0, Math.min(100, value)); }
    public void setPanelOpacity(int value) {
        int next = clampOpacity(value);
        if (panelOpacity != next) { panelOpacity = next; dirty = true; }
    }
    /** Multiply rather than replace the original alpha, including translucent themes. */
    public static int panelColor(int argb, int percent) {
        int alpha = ((argb >>> 24) * clampOpacity(percent) + 50) / 100;
        return (alpha << 24) | (argb & 0xFFFFFF);
    }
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
