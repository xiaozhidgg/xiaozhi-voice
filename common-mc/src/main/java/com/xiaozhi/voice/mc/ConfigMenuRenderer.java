package com.xiaozhi.voice.mc;

import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.server.ConfigEditor;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

import java.util.ArrayList;
import java.util.List;

/**
 * 把 {@link ConfigEditor} 的菜单数据渲染成 Minecraft 的可点击文本。
 *
 * <p>为什么用聊天栏菜单而不是箱子 GUI：
 * 本项目要覆盖 3 个加载器 × 2 个 MC 版本 = 6 个目标。箱子 GUI 需要为
 * 每套组合注册 MenuType，而且 1.20.5 之后 {@code ItemStack} 从 NBT 改成
 * DataComponents，三平台写法完全不同。聊天栏菜单只用稳定的
 * {@code Component} + {@code ClickEvent} API，一份代码 6 个目标通用。
 *
 * <p>本类只用最保守的 MC API 子集（{@code Component.literal}、
 * {@code ChatFormatting}、{@code ClickEvent}），这些在 1.20.1 与 1.21.1
 * 之间签名未变。
 */
public final class ConfigMenuRenderer {

    /** 分隔线，视觉上分组。 */
    private static final String DIVIDER = "────────────────────";

    private ConfigMenuRenderer() {
    }

    /**
     * 构建完整菜单。
     *
     * @param store 配置存储
     * @return 逐行的文本组件
     */
    public static List<Component> build(com.xiaozhi.voice.protocol.config.ConfigStore store) {
        List<Component> lines = new ArrayList<>();

        lines.add(Component.literal("═══ 小智语音 · 服务端配置 ═══")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        lines.add(Component.literal("点击 [+]/[-] 调整，或点数值用命令精确设置")
                .withStyle(ChatFormatting.DARK_GRAY));
        lines.add(Component.literal(""));

        com.xiaozhi.voice.protocol.data.ApplyMode currentMode = null;
        for (ConfigEditor.MenuItem item : ConfigEditor.buildMenu(store)) {
            if (item.key().applyMode() != currentMode) {
                currentMode = item.key().applyMode();
                if (lines.size() > 3) {
                    lines.add(Component.literal(""));
                }
                lines.add(Component.literal("▌ " + modeTitle(currentMode))
                        .withStyle(modeColor(currentMode), ChatFormatting.BOLD));
            }
            lines.add(renderItem(item));
        }

        lines.add(Component.literal(""));
        lines.add(Component.literal(DIVIDER).withStyle(ChatFormatting.DARK_GRAY));
        lines.add(Component.literal("修改会立即保存。")
                .withStyle(ChatFormatting.GRAY)
                .append(Component.literal("[恢复默认]")
                        .withStyle(clickable("xiaozhivoice resetall", "把所有配置恢复默认值"))));

        return lines;
    }

    /** 渲染单个配置项。 */
    private static Component renderItem(ConfigEditor.MenuItem item) {
        MutableComponent line = Component.literal("  " + item.label() + "：")
                .withStyle(ChatFormatting.GRAY);

        // 数值可点：点一下执行 set 命令并提示怎么填
        line.append(Component.literal(item.valueText())
                .withStyle(clickable(
                        ConfigEditor.setCommand(item.key(), suggestValue(item)),
                        "点击填入示例值；精确设置请用 /xiaozhivoice set "
                                + item.key().key() + " <值>")));

        line.append(Component.literal("  "));

        for (ConfigEditor.Button button : item.buttons()) {
            line.append(Component.literal(button.label())
                    .withStyle(clickable(button.command(),
                            item.label() + " · " + item.hint())));
            line.append(Component.literal(" "));
        }

        if (item.buttons().isEmpty()) {
            line.append(Component.literal("（用命令设置）").withStyle(ChatFormatting.DARK_GRAY));
        }

        return line;
    }

    /** 点击数值时建议填入的值：布尔/枚举走切换，数值填入当前值便于编辑。 */
    private static Object suggestValue(ConfigEditor.MenuItem item) {
        return item.key().defaultValue();
    }

    private static String modeTitle(com.xiaozhi.voice.protocol.data.ApplyMode mode) {
        return switch (mode) {
            case LIVE -> "实时生效（改完下一帧即生效）";
            case PUSH -> "保存后自动推送给在线玩家";
            case RESTART -> "需重启服务端";
        };
    }

    private static ChatFormatting modeColor(com.xiaozhi.voice.protocol.data.ApplyMode mode) {
        return switch (mode) {
            case LIVE -> ChatFormatting.GREEN;
            case PUSH -> ChatFormatting.YELLOW;
            case RESTART -> ChatFormatting.RED;
        };
    }

    /** 生成可点击样式。 */
    private static Style clickable(String command, String hoverText) {
        return Style.EMPTY
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(
                        HoverEvent.Action.SHOW_TEXT,
                        Component.literal(hoverText)))
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true);
    }

    /** 单行提示（用于命令反馈）。 */
    public static Component notice(String text, ChatFormatting color) {
        return Component.literal("[小智语音] ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal(text).withStyle(color));
    }

    /** 成功提示。 */
    public static Component success(String text) {
        return notice(text, ChatFormatting.GREEN);
    }

    /** 错误提示。 */
    public static Component error(String text) {
        return notice(text, ChatFormatting.RED);
    }

    /** 单项配置变更提示。 */
    public static Component changed(ConfigKey key, String oldValue, String newValue) {
        return notice(key.displayName() + "：" + oldValue + " → " + newValue
                        + "（" + ConfigEditor.hintOf(key) + "）",
                key.applyMode() == com.xiaozhi.voice.protocol.data.ApplyMode.RESTART
                        ? ChatFormatting.RED : ChatFormatting.GREEN);
    }
}
