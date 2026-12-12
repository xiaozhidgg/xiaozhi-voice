package com.xiaozhi.voice.protocol.data;

import com.xiaozhi.voice.protocol.Protocol;

import java.util.List;

/**
 * 服务端配置项定义。
 *
 * <p>每一项都携带元数据（类型、默认值、取值范围、生效方式、中文名），
 * 供三个地方共用：
 * <ul>
 *   <li>{@code ConfigStore} 读写与校验</li>
 *   <li>OP 配置 GUI 渲染（名称、当前值、增减范围）</li>
 *   <li>命令行 {@code /xiaozhivoice set} 的参数补全</li>
 * </ul>
 *
 * <p>放在 protocol 模块（无 MC 依赖），保证客户端也能读到生效方式用于提示。
 */
public enum ConfigKey {

    PORT("port", "语音端口", ValueKind.INT, ApplyMode.RESTART,
            24454, 1024, 65535, null,
            "UDP 语音服务监听端口。修改后需重启服务端"),

    BIND_ADDRESS("bind_address", "绑定地址", ValueKind.STRING, ApplyMode.RESTART,
            "", 0, 0, null,
            "UDP 绑定地址。留空则跟随 server.properties 的 server-ip。修改后需重启服务端"),

    VOICE_HOST("voice_host", "语音主机", ValueKind.STRING, ApplyMode.PUSH,
            "", 0, 0, null,
            "客户端连接的语音主机地址（不含端口）。留空表示与 MC 同一主机"),

    VOICE_PUBLIC_PORT("voice_public_port", "对外语音端口", ValueKind.INT, ApplyMode.PUSH,
            0, 0, 65535, null,
            "客户端连接的公网 UDP 端口。0 表示使用当前实际监听端口；不会改变本机监听"),

    VOICE_AUTO_DETECT_ON_FAILURE("voice_auto_detect_on_failure", "连接失败自动检测 IP", ValueKind.BOOLEAN, ApplyMode.PUSH,
            false, 0, 0, null,
            "启用后客户端可用检测到的游戏连接 IP 重试，仍使用服务端公布的 UDP 端口，不覆盖手动配置的主机"),

    MAX_VOICE_DISTANCE("max_voice_distance", "最大语音距离", ValueKind.DOUBLE, ApplyMode.LIVE,
            48.0D, 1.0D, 512.0D, null,
            "超过此距离听不到语音（方块）"),

    WHISPER_DISTANCE("whisper_distance", "耳语距离", ValueKind.DOUBLE, ApplyMode.LIVE,
            24.0D, 1.0D, 256.0D, null,
            "耳语模式下只在此距离内可听（方块）"),

    BROADCAST_RANGE("broadcast_range", "广播范围", ValueKind.DOUBLE, ApplyMode.LIVE,
            -1.0D, -1.0D, 512.0D, null,
            "附近语音和耳语的转发上限。负数跟随最大语音距离，群组使用独立距离"),

    CODEC("codec", "编码模式", ValueKind.ENUM, ApplyMode.PUSH,
            "VOIP", 0, 0, List.of("VOIP", "AUDIO"),
            "Opus 编码模式。VOIP 针对人声优化，AUDIO 保留更多频段"),

    ATTENUATION_MODEL("attenuation_model", "衰减模型", ValueKind.ENUM, ApplyMode.PUSH,
            "LINEAR", 0, 0, List.of("LINEAR", "INVERSE", "THRESHOLD"),
            "距离衰减曲线。LINEAR 线性均匀；INVERSE 近处清晰、远处降得快；"
                    + "THRESHOLD 阈值内不衰减、超出立刻静音"),

    ACTIVATION_MODE("activation_mode", "触发方式", ValueKind.ENUM, ApplyMode.PUSH,
            "PUSH_TO_TALK", 0, 0, List.of("PUSH_TO_TALK", "VOICE_ACTIVITY"),
            "PUSH_TO_TALK 按住键才发送；VOICE_ACTIVITY 检测到人声自动发送（免按键）"),

    MTU_SIZE("mtu_size", "MTU", ValueKind.INT, ApplyMode.PUSH,
            Protocol.DEFAULT_MTU, 256, Protocol.DEFAULT_MTU, null,
            "单帧 Opus 音频载荷上限（256~1275 字节），不含协议与加密头"),

    ENABLE_GROUPS("enable_groups", "允许群组", ValueKind.BOOLEAN, ApplyMode.PUSH,
            true, 0, 0, null,
            "关闭后暂停群组语音，保留成员关系，仍可主动退出"),

    MAX_GROUP_SIZE("max_group_size", "群组人数上限", ValueKind.INT, ApplyMode.LIVE,
            16, 2, 128, null,
            "单个语音群组的最大成员数"),

    ALLOW_RECORDING("allow_recording", "允许录音（预留）", ValueKind.BOOLEAN, ApplyMode.PUSH,
            false, 0, 0, null,
            "预留兼容字段。当前无录音功能，此项不影响通话，也不会开启音频上传"),

    KEEP_ALIVE("keep_alive", "保活间隔", ValueKind.INT, ApplyMode.PUSH,
            Protocol.DEFAULT_KEEP_ALIVE, 200, 10000, null,
            "UDP 保活包发送间隔（毫秒）。超过 3 倍未收到即判定超时"),

    SPECTATOR_INTERACTION("spectator_interaction", "观战者可通话", ValueKind.BOOLEAN, ApplyMode.LIVE,
            false, 0, 0, null,
            "观战模式玩家能否说话和收听"),

    FORCE_VOICE_CHAT("force_voice_chat", "强制客户端", ValueKind.BOOLEAN, ApplyMode.LIVE,
            false, 0, 0, null,
            "开启后要求玩家在 15 秒内完成兼容的语音握手；不要求 UDP 连通，本地房主除外"),

    ALLOW_PINGS("allow_pings", "允许标记", ValueKind.BOOLEAN, ApplyMode.LIVE,
            true, 0, 0, null,
            "是否允许玩家用语音标记位置（ping）");

    private final String key;
    private final String displayName;
    private final ValueKind kind;
    private final ApplyMode applyMode;
    private final Object defaultValue;
    private final double min;
    private final double max;
    private final List<String> choices;
    private final String description;

    ConfigKey(String key, String displayName, ValueKind kind, ApplyMode applyMode,
              Object defaultValue, double min, double max, List<String> choices,
              String description) {
        this.key = key;
        this.displayName = displayName;
        this.kind = kind;
        this.applyMode = applyMode;
        this.defaultValue = defaultValue;
        this.min = min;
        this.max = max;
        this.choices = choices;
        this.description = description;
    }

    /** TOML 文件中的键名。 */
    public String key() {
        return key;
    }

    /** 界面上显示的中文名。 */
    public String displayName() {
        return displayName;
    }

    public ValueKind kind() {
        return kind;
    }

    public ApplyMode applyMode() {
        return applyMode;
    }

    public Object defaultValue() {
        return defaultValue;
    }

    public double min() {
        return min;
    }

    public double max() {
        return max;
    }

    /** 枚举型配置的可选值，非枚举型返回空列表。 */
    public List<String> choices() {
        return choices == null ? List.of() : choices;
    }

    public String description() {
        return description;
    }

    public boolean isNumeric() {
        return kind == ValueKind.INT || kind == ValueKind.DOUBLE;
    }

    /**
     * 校验并规范化值。
     *
     * @return 规范化后的值
     * @throws IllegalArgumentException 类型不符或超出范围
     */
    public Object validate(Object value) {
        if (value == null) {
            throw new IllegalArgumentException(displayName + " 不能为 null");
        }
        return switch (kind) {
            case BOOLEAN -> {
                if (value instanceof Boolean b) {
                    yield b;
                }
                throw new IllegalArgumentException(displayName + " 应为布尔值");
            }
            case INT -> {
                int v;
                if (value instanceof Number n && n.doubleValue() == n.intValue()) {
                    v = n.intValue();
                } else {
                    throw new IllegalArgumentException(displayName + " 应为整数");
                }
                if (v < min || v > max) {
                    throw new IllegalArgumentException(
                            displayName + " 超出范围 [" + (int) min + ", " + (int) max + "]: " + v);
                }
                yield v;
            }
            case DOUBLE -> {
                double v;
                if (value instanceof Number n) {
                    v = n.doubleValue();
                } else {
                    throw new IllegalArgumentException(displayName + " 应为数值");
                }
                if (!Double.isFinite(v) || v < min || v > max) {
                    throw new IllegalArgumentException(
                            displayName + " 超出范围 [" + min + ", " + max + "]: " + v);
                }
                yield v;
            }
            case STRING -> {
                String text = String.valueOf(value);
                if (this == VOICE_HOST) {
                    text = text.trim();
                    if (text.matches("[0-9]+") || text.contains("/") || text.chars().anyMatch(Character::isWhitespace)
                            || text.indexOf(':') >= 0 && text.indexOf(':') == text.lastIndexOf(':'))
                        throw new IllegalArgumentException("语音主机请填域名或 IP，端口单独填写");
                }
                yield text;
            }
            case ENUM -> {
                String s = String.valueOf(value);
                if (!choices().contains(s)) {
                    throw new IllegalArgumentException(
                            displayName + " 取值非法: " + s + "，可选 " + choices());
                }
                yield s;
            }
        };
    }

    /** 按键名查找，找不到返回 null。 */
    public static ConfigKey byKey(String key) {
        for (ConfigKey k : values()) {
            if (k.key.equals(key)) {
                return k;
            }
        }
        return null;
    }

    /** 所有键名，用于命令补全和错误提示。 */
    public static List<String> allKeys() {
        return java.util.Arrays.stream(values()).map(ConfigKey::key).toList();
    }
}
