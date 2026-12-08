package com.xiaozhi.voice.client;

/**
 * HUD 布局常量与命中测试。
 *
 * <p>纯计算，不依赖任何渲染 API，所以能单元测试——
 * 拖拽最容易出的 bug（点不中、拖出屏幕）都能在这里测出来，
 * 不用真的开游戏。
 */
public final class HudLayout {

    /** 头像边长（像素）。16 是 MC 常见的头像尺寸（玩家列表也是 8 或 16）。 */
    public static final int FACE_SIZE = 16;

    /** 每行高度：头像 + 行间距。 */
    public static final int ROW_HEIGHT = 20;

    /** 头像与名字的间距。 */
    public static final int NAME_GAP = 4;

    /** 名字最大宽度（字符数），超出截断。 */
    public static final int MAX_NAME_CHARS = 12;

    /** 说话高亮的边框粗细。 */
    public static final int HIGHLIGHT_WIDTH = 1;

    private HudLayout() {
    }

    /** 整个 HUD 块的宽度。 */
    public static int width(String longestName) {
        int nameWidth = longestName == null ? 0 : Math.min(longestName.length(), MAX_NAME_CHARS) * 6;
        return FACE_SIZE + NAME_GAP + nameWidth;
    }

    /** 整个 HUD 块的高度。 */
    public static int height(int speakerCount) {
        return Math.max(0, speakerCount) * ROW_HEIGHT;
    }

    /** 第 index 行头像的 Y 偏移（相对 HUD 原点）。 */
    public static int rowY(int index) {
        return index * ROW_HEIGHT;
    }

    /**
     * 判断鼠标是否落在 HUD 块内（拖拽判定）。
     *
     * @param mouseX   鼠标 X
     * @param mouseY   鼠标 Y
     * @param originX  HUD 左上角 X
     * @param originY  HUD 左上角 Y
     * @param count    头像数量
     */
    public static boolean hit(int mouseX, int mouseY, int originX, int originY,
                              int count, String longestName) {
        if (count <= 0) {
            return false;
        }
        int w = width(longestName);
        int h = height(count);
        return mouseX >= originX && mouseX < originX + w
                && mouseY >= originY && mouseY < originY + h;
    }

    /**
     * 把 HUD 原点钳制在屏幕内。
     *
     * <p>不做钳制的话，玩家把窗口缩小或换分辨率后 HUD 会跑到屏幕外，
     * 再也拖不回来（只能删配置文件）。留 {@link #ROW_HEIGHT} 的
     * 边距，保证至少有一行可见。
     */
    public static int clampX(int x, int screenWidth, String longestName) {
        int w = width(longestName);
        return Math.max(0, Math.min(x, Math.max(0, screenWidth - w)));
    }

    public static int clampY(int y, int screenHeight, int count) {
        int h = height(count);
        // 至少留一行在屏幕内，否则拖没了就找不回来
        int minVisible = Math.min(h, ROW_HEIGHT);
        return Math.max(0, Math.min(y, Math.max(0, screenHeight - minVisible)));
    }

    /** 截断过长的名字。 */
    public static String truncate(String name) {
        if (name == null) {
            return "";
        }
        return name.length() <= MAX_NAME_CHARS
                ? name
                : name.substring(0, MAX_NAME_CHARS - 1) + "…";
    }
}
