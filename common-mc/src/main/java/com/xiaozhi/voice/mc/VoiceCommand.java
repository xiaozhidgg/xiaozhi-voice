package com.xiaozhi.voice.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.server.ConfigEditor;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import com.xiaozhi.voice.protocol.packet.GroupAction;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code /xiaozhivoice} 命令。
 *
 * <p>子命令：
 * <pre>
 *   /xiaozhivoice                    打开配置菜单
 *   /xiaozhivoice set &lt;键&gt; &lt;值&gt;      精确设置
 *   /xiaozhivoice reset &lt;键&gt;         恢复单项默认
 *   /xiaozhivoice resetall           恢复全部默认
 *   /xiaozhivoice push               手动推送配置给所有在线客户端
 *   /xiaozhivoice status             查看连接状态
 * </pre>
 *
 * <p>权限等级 2（OP）。命令用 Brigadier 构建——这是 Mojang 的独立库，
 * 在 1.20.1 与 1.21.1 之间 API 完全一致，不像 GUI 那样有版本差异。
 *
 * <p>各加载器只负责调用 {@link #register} 把命令挂到自己的 dispatcher 上。
 */
public final class VoiceCommand {

    private VoiceCommand() {
    }

    /** 命令执行所需的平台能力。 */
    public interface ServerContext {

        ConfigStore config();

        /** 把当前配置推送给所有在线客户端。 */
        void pushConfigToAll();

        /** 写回配置文件。 */
        void saveConfig() throws java.io.IOException;

        /** 语音服务状态摘要，用于 /xiaozhivoice status。 */
        String statusSummary();

        /** 执行群组动作（命令与网络包共用同一实现）。 */
        com.xiaozhi.voice.server.GroupManager.Result groupAction(
                java.util.UUID playerId,
                com.xiaozhi.voice.protocol.packet.GroupAction action,
                String groupId, String password, java.util.UUID target, boolean open);

        /** 玩家所在群组，不在群组返回 null。 */
        com.xiaozhi.voice.protocol.data.VoiceGroup groupOf(java.util.UUID playerId);

        /** 公开群组列表。 */
        java.util.List<com.xiaozhi.voice.protocol.data.VoiceGroup> publicGroups();

        /** 解散群组（仅所有者）。 */
        com.xiaozhi.voice.server.GroupManager.Result disbandGroup(
                java.util.UUID playerId, String groupId);
    }

    /**
     * 注册命令。
     *
     * <p>各平台在自己的命令注册事件里调用，例如
     * Fabric 的 {@code CommandRegistrationCallback}。
     */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher,
                                ServerContext context) {
        // 根命令不设权限：群组功能所有玩家都能用。
        // 配置相关子命令各自 requires(2)，避免普通玩家改服配置。
        dispatcher.register(
                Commands.literal(ConfigEditor.COMMAND_ROOT)
                        // 无参数 → 配置菜单（仅 OP，因为能改配置）
                        .executes(ctx -> {
                            if (!ctx.getSource().hasPermission(2)) {
                                ctx.getSource().sendFailure(ConfigMenuRenderer.error(
                                        "只有 OP 能打开配置菜单。查看自己的群组请用 "
                                                + "/" + ConfigEditor.COMMAND_ROOT + " group"));
                                return 0;
                            }
                            return showMenu(ctx, context);
                        })

                        // set <key> <value>
                        .then(Commands.literal("set")
                                .requires(source -> source.hasPermission(2))
                                .then(Commands.argument("key", StringArgumentType.word())
                                        .suggests((ctx, builder) ->
                                                SharedSuggestionProvider.suggest(
                                                        ConfigKey.allKeys(), builder))
                                        .then(Commands.argument("value",
                                                        StringArgumentType.greedyString())
                                                .suggests((ctx, builder) -> {
                                                    String k = StringArgumentType.getString(ctx, "key");
                                                    ConfigKey key = ConfigKey.byKey(k);
                                                    if (key == null) {
                                                        return builder.buildFuture();
                                                    }
                                                    if (!key.choices().isEmpty()) {
                                                        return SharedSuggestionProvider.suggest(
                                                                key.choices(), builder);
                                                    }
                                                    return SharedSuggestionProvider.suggest(
                                                            new String[]{String.valueOf(
                                                                    key.defaultValue())},
                                                            builder);
                                                })
                                                .executes(ctx -> setValue(ctx, context)))))

                        // reset <key>
                        .then(Commands.literal("reset")
                                .requires(source -> source.hasPermission(2))
                                .then(Commands.argument("key", StringArgumentType.word())
                                        .suggests((ctx, builder) ->
                                                SharedSuggestionProvider.suggest(
                                                        ConfigKey.allKeys(), builder))
                                        .executes(ctx -> resetOne(ctx, context))))

                        .then(Commands.literal("resetall")
                                .requires(source -> source.hasPermission(2))
                                .executes(ctx -> resetAll(ctx, context)))

                        .then(Commands.literal("push")
                                .requires(source -> source.hasPermission(2))
                                .executes(ctx -> push(ctx, context)))

                        .then(Commands.literal("status")
                                .requires(source -> source.hasPermission(2))
                                .executes(ctx -> status(ctx, context)))

                        // ── 群组（所有玩家可用）──────────────────────
                        .then(Commands.literal("group")
                                .then(Commands.literal("create")
                                        .then(Commands.argument("name",
                                                        StringArgumentType.word())
                                                .executes(ctx -> groupCreate(ctx, context, ""))
                                                .then(Commands.argument("password",
                                                                StringArgumentType.word())
                                                        .executes(ctx -> groupCreate(ctx, context,
                                                                StringArgumentType.getString(
                                                                        ctx, "password"))))))
                                .then(Commands.literal("join")
                                        .then(Commands.argument("id",
                                                        StringArgumentType.word())
                                                .executes(ctx -> groupJoin(ctx, context, ""))
                                                .then(Commands.argument("password",
                                                                StringArgumentType.word())
                                                        .executes(ctx -> groupJoin(ctx, context,
                                                                StringArgumentType.getString(
                                                                        ctx, "password"))))))
                                .then(Commands.literal("leave")
                                        .executes(ctx -> groupLeave(ctx, context)))
                                .then(Commands.literal("list")
                                        .executes(ctx -> groupList(ctx, context)))
                                .then(Commands.literal("disband")
                                        .executes(ctx -> groupDisband(ctx, context)))
                                .then(Commands.literal("kick")
                                        .then(Commands.argument("player",
                                                        net.minecraft.commands.arguments
                                                                .EntityArgument.player())
                                                .executes(ctx -> groupKick(ctx, context)))))
        );
    }

    // ── 群组子命令 ──────────────────────────────────────────

    private static int groupCreate(CommandContext<CommandSourceStack> ctx,
                                   ServerContext context, String password) {
        ServerPlayer player = playerOf(ctx);
        if (player == null) {
            return 0;
        }
        String name = StringArgumentType.getString(ctx, "name");
        // 默认公开：方便队友用 ID 直接加入。私密群组用 set 命令改造（后续扩展）
        var r = context.groupAction(player.getUUID(),
                GroupAction.CREATE, name, password, null, true);
        return reply(ctx, r);
    }

    private static int groupJoin(CommandContext<CommandSourceStack> ctx,
                                 ServerContext context, String password) {
        ServerPlayer player = playerOf(ctx);
        if (player == null) {
            return 0;
        }
        String id = StringArgumentType.getString(ctx, "id");
        var r = context.groupAction(player.getUUID(),
                GroupAction.JOIN, id, password, null, false);
        return reply(ctx, r);
    }

    private static int groupLeave(CommandContext<CommandSourceStack> ctx,
                                  ServerContext context) {
        ServerPlayer player = playerOf(ctx);
        if (player == null) {
            return 0;
        }
        return reply(ctx, context.groupAction(player.getUUID(),
                GroupAction.LEAVE, "", "", null, false));
    }

    private static int groupDisband(CommandContext<CommandSourceStack> ctx,
                                    ServerContext context) {
        ServerPlayer player = playerOf(ctx);
        if (player == null) {
            return 0;
        }
        var group = context.groupOf(player.getUUID());
        if (group == null) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error("你不在任何群组中"));
            return 0;
        }
        return reply(ctx, context.disbandGroup(player.getUUID(), group.id()));
    }

    private static int groupList(CommandContext<CommandSourceStack> ctx,
                                 ServerContext context) {
        var groups = context.publicGroups();
        if (groups.isEmpty()) {
            ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.notice(
                    "当前没有公开群组。用 /" + ConfigEditor.COMMAND_ROOT
                            + " group create <名称> 创建一个", ChatFormatting.GRAY), false);
            return 0;
        }
        ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.notice(
                "公开群组（" + groups.size() + " 个）：", ChatFormatting.GOLD), false);
        for (var g : groups) {
            ctx.getSource().sendSuccess(() -> Component.literal("  ")
                    .append(Component.literal("[" + g.id() + "]")
                            .withStyle(ChatFormatting.AQUA))
                    .append(Component.literal(" " + g.name()
                            + " · " + g.members().size() + " 人"
                            + (g.passwordProtected() ? " · 有密码" : ""))
                            .withStyle(ChatFormatting.GRAY)), false);
        }
        return groups.size();
    }

    private static int groupKick(CommandContext<CommandSourceStack> ctx,
                                 ServerContext context) {
        ServerPlayer player = playerOf(ctx);
        if (player == null) {
            return 0;
        }
        ServerPlayer target;
        try {
            target = net.minecraft.commands.arguments.EntityArgument
                    .getPlayer(ctx, "player");
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error("找不到该玩家"));
            return 0;
        }
        var group = context.groupOf(player.getUUID());
        if (group == null) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error("你不在任何群组中"));
            return 0;
        }
        return reply(ctx, context.groupAction(player.getUUID(),
                GroupAction.KICK, group.id(), "", target.getUUID(), false));
    }

    private static ServerPlayer playerOf(CommandContext<CommandSourceStack> ctx) {
        try {
            return ctx.getSource().getPlayerOrException();
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error("该命令只能由玩家执行"));
            return null;
        }
    }

    /** 统一输出群组操作结果。 */
    private static int reply(CommandContext<CommandSourceStack> ctx,
                             com.xiaozhi.voice.server.GroupManager.Result r) {
        if (!r.success()) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error(r.message()));
            return 0;
        }
        if (!r.message().isEmpty()) {
            ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.success(r.message()), false);
        }
        if (r.group() != null) {
            var g = r.group();
            ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.notice(
                    "群组 " + g.name() + " [" + g.id() + "] · "
                            + g.members().size() + " 人" + (g.open() ? " · 公开" : ""),
                    ChatFormatting.AQUA), false);
        }
        return 1;
    }
    }

    // ── 子命令实现 ──────────────────────────────────────────

    private static int showMenu(CommandContext<CommandSourceStack> ctx, ServerContext context) {
        List<Component> lines = ConfigMenuRenderer.build(context.config());
        for (Component line : lines) {
            ctx.getSource().sendSuccess(() -> line, false);
        }
        return lines.size();
    }

    private static int setValue(CommandContext<CommandSourceStack> ctx, ServerContext context) {
        String keyName = StringArgumentType.getString(ctx, "key");
        String rawValue = StringArgumentType.getString(ctx, "value").trim();

        ConfigKey key = ConfigKey.byKey(keyName);
        if (key == null) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error(
                    "未知配置项: " + keyName + "，可用: " + String.join(", ", ConfigKey.allKeys())));
            return 0;
        }

        ConfigStore store = context.config();
        Object oldValue = store.get(key);
        Object parsed;
        try {
            parsed = parseValue(key, rawValue);
        } catch (RuntimeException e) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error(
                    "值格式错误: " + rawValue + "（" + key.displayName() + " 应为 "
                            + kindName(key) + "）"));
            return 0;
        }

        try {
            boolean changed = store.set(key, parsed);
            if (!changed) {
                ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.notice(
                        key.displayName() + " 已是 " + ConfigEditor.displayValue(key, parsed),
                        ChatFormatting.GRAY), false);
                return 1;
            }
        } catch (IllegalArgumentException e) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error(e.getMessage()));
            return 0;
        }

        persist(ctx, context);

        ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.changed(
                key,
                ConfigEditor.displayValue(key, oldValue),
                ConfigEditor.displayValue(key, parsed)), true);

        // 需推送的项改完立即推送；实时生效的项无需推送，客户端下次读到的就是新值
        if (key.applyMode() == com.xiaozhi.voice.protocol.data.ApplyMode.PUSH) {
            context.pushConfigToAll();
        }
        return 1;
    }

    private static int resetOne(CommandContext<CommandSourceStack> ctx, ServerContext context) {
        String keyName = StringArgumentType.getString(ctx, "key");
        ConfigKey key = ConfigKey.byKey(keyName);
        if (key == null) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error("未知配置项: " + keyName));
            return 0;
        }

        ConfigStore store = context.config();
        Object oldValue = store.get(key);
        store.reset(key);
        persist(ctx, context);

        ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.changed(
                key,
                ConfigEditor.displayValue(key, oldValue),
                ConfigEditor.displayValue(key, key.defaultValue())), true);

        if (key.applyMode() == com.xiaozhi.voice.protocol.data.ApplyMode.PUSH) {
            context.pushConfigToAll();
        }
        return 1;
    }

    private static int resetAll(CommandContext<CommandSourceStack> ctx, ServerContext context) {
        context.config().resetToDefaults();
        persist(ctx, context);
        context.pushConfigToAll();

        ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.success(
                "所有配置已恢复默认值"), true);
        return 1;
    }

    private static int push(CommandContext<CommandSourceStack> ctx, ServerContext context) {
        context.pushConfigToAll();
        ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.success(
                "配置已推送给所有在线玩家"), true);
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> ctx, ServerContext context) {
        String summary = context.statusSummary();
        ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.notice(summary,
                ChatFormatting.AQUA), false);
        return 1;
    }

    // ── 辅助 ────────────────────────────────────────────────

    private static void persist(CommandContext<CommandSourceStack> ctx, ServerContext context) {
        try {
            context.saveConfig();
        } catch (java.io.IOException e) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error(
                    "保存配置失败: " + e.getMessage()));
        }
    }

    /** 按配置项类型解析字符串值。 */
    static Object parseValue(ConfigKey key, String raw) {
        return switch (key.kind()) {
            case BOOLEAN -> {
                String v = raw.toLowerCase(java.util.Locale.ROOT);
                if (v.equals("true") || v.equals("on") || v.equals("是") || v.equals("开")) {
                    yield Boolean.TRUE;
                }
                if (v.equals("false") || v.equals("off") || v.equals("否") || v.equals("关")) {
                    yield Boolean.FALSE;
                }
                throw new IllegalArgumentException("无法识别的布尔值: " + raw);
            }
            case INT -> Integer.parseInt(raw);
            case DOUBLE -> Double.parseDouble(raw);
            case STRING, ENUM -> raw;
        };
    }

    private static String kindName(ConfigKey key) {
        return switch (key.kind()) {
            case BOOLEAN -> "true/false";
            case INT -> "整数";
            case DOUBLE -> "数值";
            case STRING -> "文本";
            case ENUM -> String.join("/", key.choices());
        };
    }

    /** 供平台层生成帮助信息。 */
    public static List<String> usageLines() {
        List<String> lines = new ArrayList<>();
        lines.add("/" + ConfigEditor.COMMAND_ROOT + " — 打开配置菜单");
        lines.add("/" + ConfigEditor.COMMAND_ROOT + " set <键> <值> — 精确设置");
        lines.add("/" + ConfigEditor.COMMAND_ROOT + " reset <键> — 恢复单项默认");
        lines.add("/" + ConfigEditor.COMMAND_ROOT + " resetall — 恢复全部默认");
        lines.add("/" + ConfigEditor.COMMAND_ROOT + " push — 推送配置给在线玩家");
        lines.add("/" + ConfigEditor.COMMAND_ROOT + " status — 查看状态");
        return lines;
    }
}
