package com.xiaozhi.voice.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;

/**
 * HUD 位置与拖拽状态。
 *
 * <p>位置存在客户端本地（每个玩家自己的偏好），格式用 {@link Properties}
 * 而不是 JSON——只存两个整数，没必要为此引入 JSON 解析。
 *
 * <p>线程模型：只在客户端主线程（渲染/输入回调）里访问，不加锁。
 */
public final class HudPosition {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    private static final String KEY_X = "hud.x";
    private static final String KEY_Y = "hud.y";
    private static final String KEY_SHOW_NAMES = "hud.showNames";

    /** 默认位置：左上角留一点边距。 */
    private static final int DEFAULT_X = 4;
    private static final int DEFAULT_Y = 4;

    private int x = DEFAULT_X;
    private int y = DEFAULT_Y;
    // Normalized screen coordinates (0-10000) keep the subtitle anchor stable on resize.
    private int captionX = -1, captionBottom = -1;

    public enum IdentityDisplay { FACE_AND_NAME, FACE_ONLY, NAME_ONLY }
    private IdentityDisplay identityDisplay = IdentityDisplay.FACE_AND_NAME;
    private boolean pinGroupMembers;
    public enum TargetDisplay { BADGE, TEXT, SPEAKING_ONLY, OFF }
    private TargetDisplay targetDisplay = TargetDisplay.BADGE;
    private int scalePercent = 100;

    private boolean loaded;

    /** 拖拽中：鼠标相对 HUD 原点的偏移，避免拖起来时"跳一下"。 */
    private boolean dragging;
    private int dragOffsetX;
    private int dragOffsetY;

    /** 位置有改动，待保存。 */
    private boolean dirty;

    // ── 读写 ────────────────────────────────────────────────

    /** 从磁盘加载。文件不存在时用默认位置。 */
    public void load(Path configDir) {
        if (loaded || configDir == null) {
            return;
        }
        loaded = true;

        Properties props;
        try {
            props = ClientVoiceSettings.read(configDir);
        } catch (IOException e) {
            LOG.warn("读取 HUD 位置失败，用默认位置: {}", e.toString());
            return;
        }

        x = parseInt(props.getProperty(KEY_X), DEFAULT_X);
        y = parseInt(props.getProperty(KEY_Y), DEFAULT_Y);
        captionX = readCaptionAnchor(props.getProperty("hud.captionX"));
        captionBottom = readCaptionAnchor(props.getProperty("hud.captionBottom"));
        IdentityDisplay legacy = Boolean.parseBoolean(props.getProperty(KEY_SHOW_NAMES, "true"))
                ? IdentityDisplay.FACE_AND_NAME : IdentityDisplay.FACE_ONLY;
        try { identityDisplay = IdentityDisplay.valueOf(props.getProperty("hud.identityDisplay", legacy.name())); }
        catch (IllegalArgumentException ignored) { identityDisplay = legacy; }
        pinGroupMembers = Boolean.parseBoolean(props.getProperty("hud.pinGroupMembers", "false"));
        scalePercent = clampScale(parseInt(props.getProperty("hud.scale"), 100));
        try { targetDisplay = TargetDisplay.valueOf(props.getProperty("hud.targetDisplay", "BADGE")); }
        catch (IllegalArgumentException ignored) { targetDisplay = TargetDisplay.BADGE; }
    }

    /** 保存。只在有改动时写盘。 */
    public void saveIfDirty(Path configDir) {
        if (!dirty || configDir == null) {
            return;
        }
        try {
            ClientVoiceSettings.update(configDir, props -> {
                props.setProperty(KEY_X, String.valueOf(x));
                props.setProperty(KEY_Y, String.valueOf(y));
                if(captionX<0||captionBottom<0) { props.remove("hud.captionX"); props.remove("hud.captionBottom"); }
                else { props.setProperty("hud.captionX",String.valueOf(captionX)); props.setProperty("hud.captionBottom",String.valueOf(captionBottom)); }
                props.setProperty(KEY_SHOW_NAMES, String.valueOf(showNames()));
                props.setProperty("hud.identityDisplay", identityDisplay.name());
                props.setProperty("hud.pinGroupMembers", String.valueOf(pinGroupMembers));
                props.setProperty("hud.scale", String.valueOf(scalePercent));
                props.setProperty("hud.targetDisplay", targetDisplay.name());
            });
            dirty = false;
        } catch (IOException e) {
            LOG.warn("保存 HUD 位置失败: {}", e.toString());
        }
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    // ── 坐标 ────────────────────────────────────────────────

    /** 实际渲染用的 X（已按屏幕宽度钳制）。 */
    public int renderX(int screenWidth, String longestName) {
        return HudLayout.clampX(x, screenWidth, longestName);
    }

    /** 实际渲染用的 Y（已按屏幕高度钳制）。 */
    public int renderY(int screenHeight, int count) {
        return HudLayout.clampY(y, screenHeight, count);
    }

    public boolean showNames() { return identityDisplay != IdentityDisplay.FACE_ONLY; }
    public boolean showFaces() { return identityDisplay != IdentityDisplay.NAME_ONLY; }
    public IdentityDisplay identityDisplay() { return identityDisplay; }
    public void nextIdentityDisplay() {
        var values = IdentityDisplay.values();
        identityDisplay = values[(identityDisplay.ordinal() + 1) % values.length];
        dirty = true;
    }
    public boolean pinGroupMembers() { return pinGroupMembers; }
    public void togglePinGroupMembers() { pinGroupMembers = !pinGroupMembers; dirty = true; }

    public TargetDisplay targetDisplay() { return targetDisplay; }
    public void nextTargetDisplay() { targetDisplay = TargetDisplay.values()[(targetDisplay.ordinal()+1)%TargetDisplay.values().length]; dirty = true; }
    public int scalePercent() { return scalePercent; }
    public float scale() { return scalePercent / 100f; }
    private static int clampScale(int value) { return Math.max(50, Math.min(200, value)); }
    public void setScalePercent(int value) { scalePercent = clampScale(value); dirty = true; }
    public void resetPosition() { set(DEFAULT_X, DEFAULT_Y); }
    private static int readCaptionAnchor(String text) {
        int value=parseInt(text,-1);
        return value<0||value>10_000?-1:value;
    }
    private static int normalizeCaptionAnchor(int pixel,int size) {
        return Math.round(10_000f * Math.max(0,Math.min(pixel,size)) / Math.max(1,size));
    }
    public void setCaptionAnchor(int centerX,int bottomY,int screenWidth,int screenHeight) {
        captionX=normalizeCaptionAnchor(centerX,screenWidth);
        captionBottom=normalizeCaptionAnchor(bottomY,screenHeight);
        dirty=true;
    }
    public void resetCaptionAnchor() { captionX=captionBottom=-1;dirty=true; }
    public int captionCenter(int width) { return captionX<0?width/2:Math.round(width*captionX/10_000f); }
    public int captionBottom(int height) { return captionBottom<0?height-58:Math.round(height*captionBottom/10_000f); }
    public static int clampToScreen(int value, int screen, int extent) { return Math.max(0, Math.min(value, screen - extent)); }

    // ── 拖拽 ────────────────────────────────────────────────

    /**
     * 按下时调用。落在 HUD 块内则开始拖拽。
     *
     * @return 是否开始拖拽
     */
    public boolean beginDrag(int mouseX, int mouseY, int screenWidth, int screenHeight,
                            int count, String longestName) {
        int originX = renderX(screenWidth, longestName);
        int originY = renderY(screenHeight, count);
        if (!HudLayout.hit(mouseX, mouseY, originX, originY, count, longestName)) {
            return false;
        }
        dragging = true;
        dragOffsetX = mouseX - originX;
        dragOffsetY = mouseY - originY;
        return true;
    }

    /** 拖动中调用。传入实时的鼠标坐标与屏幕尺寸。 */
    public void updateDrag(int mouseX, int mouseY, int screenWidth, int screenHeight,
                           int count, String longestName) {
        if (!dragging) {
            return;
        }
        x = mouseX - dragOffsetX;
        y = mouseY - dragOffsetY;
        // 立刻钳制，避免拖出屏幕后松手就"丢失"
        x = HudLayout.clampX(x, screenWidth, longestName);
        y = HudLayout.clampY(y, screenHeight, count);
        dirty = true;
    }

    /** 松开时调用。 */
    public void endDrag() {
        if (dragging) {
            dragging = false;
            dirty = true;
        }
    }

    public boolean isDragging() {
        return dragging;
    }

    /** 设置位置（测试与"重置"用）。 */
    public void set(int x, int y) {
        this.x = x;
        this.y = y;
        this.dirty = true;
    }

    public int rawX() {
        return x;
    }

    public int rawY() {
        return y;
    }
}
