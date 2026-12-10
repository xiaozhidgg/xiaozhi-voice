package com.xiaozhi.voice.client.caption;

import java.util.Properties;

/** Local-only settings. Never transmitted through Minecraft or printed in logs. */
public final class CaptionSettings {
    public enum Channel { NEARBY, GROUP, WHISPER;
        public static Channel of(boolean group, boolean whisper) { return whisper ? WHISPER : group ? GROUP : NEARBY; }
    }
    public static final int WHITE = 0xFFFFFF, GREEN = 0x55FF55;
    private boolean enabled;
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
        apply(Boolean.parseBoolean(p.getProperty("captions.enabled", "false")),p.getProperty("captions.xfyun.appId", ""),
                p.getProperty("captions.xfyun.apiKey", ""), readColor(p, Channel.NEARBY), readColor(p, Channel.GROUP), readColor(p, Channel.WHISPER));
    }
    private static String key(Channel c) { return "captions.color."+c.name().toLowerCase(java.util.Locale.ROOT); }
    private static int readColor(Properties p, Channel c) {
        try { return parseColor(p.getProperty(key(c),hex(defaultColor(c)))); }
        catch (IllegalArgumentException ignored) { return defaultColor(c); }
    }
    public void write(Properties p) {
        p.setProperty("captions.enabled", Boolean.toString(enabled));
        if (appId.isEmpty()) p.remove("captions.xfyun.appId"); else p.setProperty("captions.xfyun.appId",appId);
        if (apiKey.isEmpty()) p.remove("captions.xfyun.apiKey"); else p.setProperty("captions.xfyun.apiKey",apiKey);
        for (Channel c : Channel.values()) p.setProperty(key(c),hex(color(c)));
    }
}
