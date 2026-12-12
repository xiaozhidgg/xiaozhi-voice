package com.xiaozhi.voice.client.caption;

import java.util.Properties;

/** Local-only settings. Never transmitted through Minecraft or printed in logs. */
public final class CaptionSettings {
    public enum Channel { NEARBY, GROUP, WHISPER;
        public static Channel of(boolean group, boolean whisper) { return whisper ? WHISPER : group ? GROUP : NEARBY; }
    }
    public static final int WHITE = 0xFFFFFF, GREEN = 0x55FF55;
    private boolean enabled;
    public record Display(boolean screen, boolean bubbles) {
        public static final Display DEFAULT = new Display(true, false);
    }
    private Display display = Display.DEFAULT;
    public Display display() { return display; }
    public void setDisplay(Display value) { display = java.util.Objects.requireNonNull(value); }
    public record Retention(int limit, int seconds) {
        public static final int MIN_LIMIT=1, MAX_LIMIT=30, MIN_SECONDS=1, MAX_SECONDS=120;
        public static final Retention DEFAULT = new Retention(3, 5);
        public Retention {
            limit = Math.max(MIN_LIMIT, Math.min(MAX_LIMIT, limit));
            seconds = Math.max(MIN_SECONDS, Math.min(MAX_SECONDS, seconds));
        }
    }
    private Retention retention = Retention.DEFAULT;
    public Retention retention() { return retention; }
    public void setRetention(Retention value) { retention=java.util.Objects.requireNonNull(value); }
    private String appId = "", apiKey = "";
    private final int[] colors = { WHITE, WHITE, GREEN };
    public boolean enabled() { return enabled; }
    public String appId() { return appId; }
    public String apiKey() { return apiKey; }
    public int color(Channel channel) { return colors[channel.ordinal()]; }
    public boolean ready() { return validCredentials(appId, apiKey); }
    public static boolean validCredentials(String app, String key) {
        return app.matches("[a-zA-Z0-9_-]{1,64}") && key.matches("[a-zA-Z0-9_+/=-]{1,128}");
    }
    public static int parseColor(String text) {
        var clean = text.trim();
        if (!clean.matches("#?[0-9a-fA-F]{6}")) throw new IllegalArgumentException("Expected RGB hex");
        return Integer.parseInt(clean.replace("#", ""),16);
    }
    public static String hex(int rgb) { return String.format(java.util.Locale.ROOT, "#%06X", rgb & WHITE); }
    public static int defaultColor(Channel c) { return c == Channel.WHISPER ? GREEN : WHITE; }
    public void apply(boolean enabled, String app, String key, int nearby, int group, int whisper) {
        appId = app.trim(); apiKey = key.trim();
        this.enabled = enabled && ready();
        colors[0] = nearby & WHITE; colors[1] = group & WHITE; colors[2] = whisper & WHITE;
    }
    public void read(Properties p) {
        display = new Display(Boolean.parseBoolean(p.getProperty("captions.display.screen", "true")),
                Boolean.parseBoolean(p.getProperty("captions.display.bubbles", "false")));
        // Reuse saved slider values, not the old opt-in flag for the separate history list.
        retention = new Retention(
                readNumber(p,"captions.screen.limit",readNumber(p,"captions.history.limit",Retention.DEFAULT.limit())),
                readNumber(p,"captions.screen.seconds",readNumber(p,"captions.history.seconds",Retention.DEFAULT.seconds())));
        apply(Boolean.parseBoolean(p.getProperty("captions.enabled", "false")),p.getProperty("captions.xfyun.appId", ""),
                p.getProperty("captions.xfyun.apiKey", ""), readColor(p, Channel.NEARBY), readColor(p, Channel.GROUP), readColor(p, Channel.WHISPER));
    }
    private static int readNumber(Properties props,String key,int fallback) {
        try { return Integer.parseInt(props.getProperty(key, "").trim()); }
        catch (NumberFormatException e) { return fallback; }
    }
    private static String key(Channel c) { return "captions.color."+c.name().toLowerCase(java.util.Locale.ROOT); }
    private static int readColor(Properties p, Channel c) {
        try { return parseColor(p.getProperty(key(c),hex(defaultColor(c)))); }
        catch (IllegalArgumentException ignored) { return defaultColor(c); }
    }
    public void write(Properties p) {
        p.setProperty("captions.enabled", Boolean.toString(enabled));
        p.setProperty("captions.display.screen", Boolean.toString(display.screen()));
        p.setProperty("captions.display.bubbles", Boolean.toString(display.bubbles()));
        p.remove("captions.history.enabled");
        p.remove("captions.history.limit");
        p.remove("captions.history.seconds");
        p.setProperty("captions.screen.limit", Integer.toString(retention.limit()));
        p.setProperty("captions.screen.seconds", Integer.toString(retention.seconds()));
        if (appId.isEmpty()) p.remove("captions.xfyun.appId"); else p.setProperty("captions.xfyun.appId",appId);
        if (apiKey.isEmpty()) p.remove("captions.xfyun.apiKey"); else p.setProperty("captions.xfyun.apiKey",apiKey);
        for (Channel c : Channel.values()) p.setProperty(key(c),hex(color(c)));
    }
}
