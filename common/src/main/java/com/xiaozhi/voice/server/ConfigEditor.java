package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ApplyMode;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.data.ValueKind;

import java.util.ArrayList;
import java.util.List;

/**
 * 配置菜单构建。
 *
 * <p>本类只产出**平台无关的菜单数据**（标签、按钮、命令），不含任何 Minecraft 类。
 * 渲染层（各加载器）负责把它转成 MC 的可点击文本。
 *
 * <p>这样做的好处：菜单逻辑可以完整单测——包括边界钳制、枚举循环、
 * 只读项处理这些容易出错的细节。
 */
public final class ConfigEditor {

    private ConfigEditor() {
    }

    /**
     * 一个可点击按钮。
     *
     * @param label   显示文本，如 {@code "[+4]"}
     * @param command 点击后执行的命令（不带前导斜杠）
     */
    public record Button(String label, String command) {
    }

    /**
     * 一个配置项在菜单中的呈现。
     *
     * @param key       配置项
     * @param label     中文名
     * @param valueText 当前值的显示文本
     * @param buttons   可点击按钮，空表示该项只能用命令设置
     * @param hint      生效方式提示，如 "实时生效" / "需重启"
     */
    public record MenuItem(
            ConfigKey key,
            String label,
            String valueText,
            List<Button> buttons,
            String hint
    ) {

        /** 该项是否有可点击按钮。 */
        public boolean isClickable() {
            return !buttons.isEmpty();
        }
    }

    /** 命令根名。 */
    public static final String COMMAND_ROOT = "xiaozhivoice";

    /**
     * 构建完整菜单。
     *
     * <p>按生效方式分组：实时生效 → 需推送 → 需重启。玩家最常改的在前。
     */
    public static List<MenuItem> buildMenu(ConfigStore store) {
        List<MenuItem> menu = new ArrayList<>();

        for (ApplyMode mode : List.of(ApplyMode.LIVE, ApplyMode.PUSH, ApplyMode.RESTART)) {
            for (ConfigKey key : ConfigKey.values()) {
                if (key.applyMode() != mode) {
                    continue;
                }
                menu.add(buildItem(store, key));
            }
        }
        return menu;
    }

    /** 构建单个配置项。 */
    public static MenuItem buildItem(ConfigStore store, ConfigKey key) {
        Object current = store.get(key);
        String valueText = displayValue(key, current);
        List<Button> buttons = new ArrayList<>();

        switch (key.kind()) {
            case BOOLEAN -> {
                boolean b = (Boolean) current;
                buttons.add(new Button(
                        b ? "[已开启]" : "[已关闭]",
                        setCommand(key, !b)));
            }
            case ENUM -> {
                String next = nextChoice(key, String.valueOf(current));
                if (next != null) {
                    buttons.add(new Button("[切换]", setCommand(key, next)));
                }
            }
            case INT, DOUBLE -> {
                String up = stepped(key, current, +1);
                String down = stepped(key, current, -1);
                if (up != null) {
                    buttons.add(new Button("[+]", setCommand(key, up)));
                }
                if (down != null) {
                    buttons.add(new Button("[-]", setCommand(key, down)));
                }
            }
            case STRING -> {
                // 字符串型没有合理的"增减"，只能用命令精确设置。
                // 判断用原始值而非 valueText——空串的显示文本是"（空）"，
                // 拿它判断会永远非空，给空值也加上清空按钮。
                String raw = String.valueOf(current);
                if (!raw.isEmpty()) {
                    buttons.add(new Button("[清空]", setCommand(key, "")));
                }
            }
        }

        return new MenuItem(key, key.displayName(), valueText, List.copyOf(buttons),
                hintOf(key));
    }

    // ── 数值步进 ────────────────────────────────────────────

    /**
     * 单项步长。
     *
     * <p>端口用 1 步进实际很难用（要从 24454 调到 25565 得点 1000 次），
     * 但增大步长又容易越过合法端口。所以端口给 1，并在提示里引导用
     * {@code /xiaozhivoice set port <值>}。
     */
    public static double stepOf(ConfigKey key) {
        return switch (key) {
            case PORT -> 1;
            case MTU_SIZE -> 25;
            case KEEP_ALIVE -> 100;
            case MAX_VOICE_DISTANCE, WHISPER_DISTANCE, BROADCAST_RANGE -> 4;
            default -> 1;
        };
    }

    /**
     * 计算步进后的值。
     *
     * @param direction +1 递增，-1 递减
     * @return 新值的字符串表示；到达边界时返回 null（表示按钮不可用）
     */
    static String stepped(ConfigKey key, Object current, int direction) {
        double step = stepOf(key) * direction;
        double value = ((Number) current).doubleValue() + step;
        double clamped = Math.max(key.min(), Math.min(key.max(), value));
        if (clamped == ((Number) current).doubleValue()) {
            return null;  // 已在边界，不该给出无效按钮
        }
        if (key.kind() == ValueKind.INT) {
            return String.valueOf((int) clamped);
        }
        return formatDouble(clamped);
    }

    /** 取枚举的下一个可选值（循环）。 */
    static String nextChoice(ConfigKey key, String current) {
        List<String> choices = key.choices();
        if (choices.isEmpty()) {
            return null;
        }
        int idx = choices.indexOf(current);
        if (idx < 0) {
            return choices.get(0);
        }
        return choices.get((idx + 1) % choices.size());
    }

    // ── 文本 ────────────────────────────────────────────────

    /** 值的显示文本。布尔值转成中文，字符串加引号便于辨认空格。 */
    public static String displayValue(ConfigKey key, Object value) {
        if (value == null) {
            return "—";
        }
        return switch (key.kind()) {
            case BOOLEAN -> ((Boolean) value) ? "开" : "关";
            case DOUBLE -> formatDouble(((Number) value).doubleValue());
            case INT -> String.valueOf(((Number) value).intValue());
            case STRING -> value.toString().isEmpty() ? "（空）" : "\"" + value + "\"";
            case ENUM -> String.valueOf(value);
        };
    }

    /** 浮点格式化：整数也保留一位小数，避免 48 和 48.0 两种写法混用。 */
    static String formatDouble(double d) {
        if (d == Math.rint(d) && !Double.isInfinite(d)) {
            return String.format(java.util.Locale.ROOT, "%.1f", d);
        }
        return String.format(java.util.Locale.ROOT, "%s", d);
    }

    /** 生效方式的中文提示。 */
    public static String hintOf(ConfigKey key) {
        return switch (key.applyMode()) {
            case LIVE -> "实时生效";
            case PUSH -> "保存后自动推送给在线玩家";
            case RESTART -> "需重启服务端";
        };
    }

    /** 生成 set 命令。 */
    public static String setCommand(ConfigKey key, Object value) {
        String v = value instanceof String s ? s : String.valueOf(value);
        return COMMAND_ROOT + " set " + key.key() + " " + v;
    }
}
