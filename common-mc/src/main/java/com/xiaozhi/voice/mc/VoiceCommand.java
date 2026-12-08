package com.xiaozhi.voice.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.server.AdminConfigService;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.server.ConfigEditor;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntBiFunction;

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
    public static final String INVITE_LINK = "xiaozhivoice-invite";

    private VoiceCommand() {
    }

    /** 命令执行所需的平台能力。 */
    public interface ServerContext {

        ConfigStore config();

        /** 把当前配置推送给所有在线客户端。 */
        void pushConfigToAll();

        /** 与原生配置界面共用读写逻辑。 */
        AdminConfigService configAdmin();

        /** 语音服务状态摘要，用于 /xiaozhivoice status。 */
        String statusSummary();

        default boolean openGroupInvite(ServerPlayer player, String token) { return false; }
    }

    /**
     * 注册命令。
     *
     * <p>各平台在自己的命令注册事件里调用，例如
     * Fabric 的 {@code CommandRegistrationCallback}。
     */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher,
                                ServerContext context) {
        registerDeferred(dispatcher, source -> context);
    }

    /** 命令树可先于语音服务创建；执行时再查所属服务器的上下文。 */
    public static void registerDeferred(CommandDispatcher<CommandSourceStack> dispatcher,
                                        Function<CommandSourceStack, ServerContext> contextForSource) {
        // Vanilla clickable chat invokes this bridge. It opens a dialog, never joins directly.
        dispatcher.register(Commands.literal(INVITE_LINK)
                .requires(source -> source.getEntity() instanceof ServerPlayer)
                .then(Commands.argument("token", StringArgumentType.word()).executes(ctx -> {
                    var source = ctx.getSource();
                    var context = contextForSource.apply(source);
                    if (context != null && context.openGroupInvite(source.getPlayerOrException(), StringArgumentType.getString(ctx, "token"))) return 1;
                    source.sendFailure(Component.translatable("screen.xiaozhi_voice.invite.expired"));
                    return 0;
                })));
        dispatcher.register(
                Commands.literal(ConfigEditor.COMMAND_ROOT)
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> run(ctx, contextForSource, VoiceCommand::showMenu))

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
                                                .executes(ctx -> run(ctx, contextForSource, VoiceCommand::setValue)))))

                        // reset <key>
                        .then(Commands.literal("reset")
                                .requires(source -> source.hasPermission(2))
                                .then(Commands.argument("key", StringArgumentType.word())
                                        .suggests((ctx, builder) ->
                                                SharedSuggestionProvider.suggest(
                                                        ConfigKey.allKeys(), builder))
                                        .executes(ctx -> run(ctx, contextForSource, VoiceCommand::resetOne))))

                        .then(Commands.literal("resetall")
                                .requires(source -> source.hasPermission(2))
                                .executes(ctx -> run(ctx, contextForSource, VoiceCommand::resetAll)))

                        .then(Commands.literal("push")
                                .requires(source -> source.hasPermission(2))
                                .executes(ctx -> run(ctx, contextForSource, VoiceCommand::push)))

                        .then(Commands.literal("status")
                                .requires(source -> source.hasPermission(2))
                                .executes(ctx -> run(ctx, contextForSource, VoiceCommand::status)))
        );
    }

    private static int run(CommandContext<CommandSourceStack> ctx,
                           Function<CommandSourceStack, ServerContext> contextForSource,
                           ToIntBiFunction<CommandContext<CommandSourceStack>, ServerContext> operation) {
        ServerContext context = contextForSource.apply(ctx.getSource());
        if (context == null) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error("语音服务未初始化"));
            return 0;
        }
        return operation.applyAsInt(ctx, context);
    }

    // ── 配置子命令实现 ──────────────────────────────────────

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
        try {
            if (!context.configAdmin().set(key, rawValue)) {
                ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.notice(
                        key.displayName() + " 已是 " + ConfigEditor.displayValue(key, oldValue),
                        ChatFormatting.GRAY), false);
                return 1;
            }
        } catch (IllegalArgumentException e) {
            ctx.getSource().sendFailure(ConfigMenuRenderer.error(e.getMessage()));
            return 0;
        } catch (IOException e) {
            return saveFailure(ctx, e);
        }

        Object newValue = store.get(key);
        ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.changed(key, ConfigEditor.displayValue(key, oldValue),
                ConfigEditor.displayValue(key, newValue)), true);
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
        try {
            context.configAdmin().reset(key);
        } catch (IOException e) {
            return saveFailure(ctx, e);
        }
        ctx.getSource().sendSuccess(() -> ConfigMenuRenderer.changed(key, ConfigEditor.displayValue(key, oldValue),
                ConfigEditor.displayValue(key, key.defaultValue())), true);
        return 1;
    }

    private static int resetAll(CommandContext<CommandSourceStack> ctx, ServerContext context) {
        try {
            context.configAdmin().resetAll();
        } catch (IOException e) {
            return saveFailure(ctx, e);
        }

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

    private static int saveFailure(CommandContext<CommandSourceStack> ctx, IOException error) {
        ctx.getSource().sendFailure(ConfigMenuRenderer.error("保存配置失败: " + error.getMessage()));
        return 0;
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
