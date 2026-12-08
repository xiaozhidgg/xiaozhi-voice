package com.xiaozhi.voice.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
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

    private static final String FILE_NAME = "xiaozhi-voice-client.properties";
    private static final String KEY_X = "hud.x";
    private static final String KEY_Y = "hud.y";
    private static final String KEY_SHOW_NAMES = "hud.showNames";

    /** 默认位置：左上角留一点边距。 */
    private static final int DEFAULT_X = 4;
    private static final int DEFAULT_Y = 4;

    private int x = DEFAULT_X;
    private int y = DEFAULT_Y;

    /** 是否显示名字（可在配置里关掉，只留头像）。 */
    private boolean showNames = true;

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

        Path file = configDir.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) {
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            props.load(in);
        } catch (IOException e) {
            LOG.warn("读取 HUD 位置失败，用默认位置: {}", e.toString());
            return;
        }

        x = parseInt(props.getProperty(KEY_X), DEFAULT_X);
        y = parseInt(props.getProperty(KEY_Y), DEFAULT_Y);
        showNames = Boolean.parseBoolean(props.getProperty(KEY_SHOW_NAMES, "true"));
    }

    /** 保存。只在有改动时写盘。 */
    public void saveIfDirty(Path configDir) {
        if (!dirty || configDir == null) {
            return;
        }
        Properties props = new Properties();
        props.setProperty(KEY_X, String.valueOf(x));
        props.setProperty(KEY_Y, String.valueOf(y));
        props.setProperty(KEY_SHOW_NAMES, String.valueOf(showNames));

        Path file = configDir.resolve(FILE_NAME);
        try {
            Files.createDirectories(configDir);
            try (OutputStream out = Files.newOutputStream(file)) {
                props.store(out, "xiaozhi-voice client settings");
            }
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

    public boolean showNames() {
        return showNames;
    }

    public void toggleShowNames() {
        showNames = !showNames;
        dirty = true;
    }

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
