package com.xiaozhi.voice.protocol.config;

import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.data.ValueKind;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 极简 TOML 读写。
 *
 * <p>只支持本项目需要的子集：注释、空行、{@code key = value}。
 * 不支持表（{@code [section]}）、数组、内联表——配置是扁平结构，
 * 引入完整 TOML 库只会带来依赖和兼容负担。
 *
 * <p>解析容错：无法识别的行跳过而不是报错，避免玩家手改配置
 * 写错一个字符就整个服务端起不来。
 */
final class Toml {

    private Toml() {
    }

    /** 解析结果：键值对 + 跳过的行数（用于日志提示）。 */
    record Result(java.util.Map<String, Object> values, int skippedLines) {
    }

    static Result parse(String content) {
        java.util.Map<String, Object> values = new java.util.LinkedHashMap<>();
        int skipped = 0;

        for (String rawLine : content.split("\r?\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eq = indexOfUnquoted(line, '=');
            if (eq < 0) {
                skipped++;
                continue;
            }
            String key = line.substring(0, eq).trim();
            String rawValue = line.substring(eq + 1).trim();
            if (key.isEmpty() || rawValue.isEmpty()) {
                skipped++;
                continue;
            }
            try {
                values.put(key, parseValue(rawValue));
            } catch (RuntimeException e) {
                skipped++;
            }
        }
        return new Result(values, skipped);
    }

    /** 找到不在引号内的等号位置。 */
    private static int indexOfUnquoted(String s, char target) {
        boolean inString = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' && (i == 0 || s.charAt(i - 1) != '\\')) {
                inString = !inString;
            } else if (c == target && !inString) {
                return i;
            }
        }
        return -1;
    }

    private static Object parseValue(String raw) {
        // 去掉行尾注释（引号外的 #）
        String v = stripTrailingComment(raw).trim();
        if (v.isEmpty()) {
            return "";
        }
        if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) {
            return unescape(v.substring(1, v.length() - 1));
        }
        if ("true".equalsIgnoreCase(v)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(v)) {
            return Boolean.FALSE;
        }
        // 整数
        if (v.matches("[-+]?\\d+")) {
            try {
                return Integer.parseInt(v);
            } catch (NumberFormatException ignored) {
                // 超出 int 范围，按 double 处理
            }
        }
        // 浮点
        if (v.matches("[-+]?(\\d+\\.\\d*|\\.\\d+|\\d+)([eE][-+]?\\d+)?")) {
            return Double.parseDouble(v);
        }
        // 未加引号的字符串，按原样收下
        return v;
    }

    private static String stripTrailingComment(String s) {
        boolean inString = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' && (i == 0 || s.charAt(i - 1) != '\\')) {
                inString = !inString;
            } else if (c == '#' && !inString) {
                return s.substring(0, i);
            }
        }
        return s;
    }

    private static String unescape(String s) {
        return s.replace("\\\"", "\"")
                .replace("\\n", "\n")
                .replace("\\t", "\t")
                .replace("\\\\", "\\");
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\t", "\\t");
    }

    /** 把一个值序列化成 TOML 字面量。 */
    static String formatValue(Object value, ValueKind kind) {
        return switch (kind) {
            case BOOLEAN -> String.valueOf((Boolean) value);
            case INT -> String.valueOf(((Number) value).intValue());
            case DOUBLE -> formatDouble(((Number) value).doubleValue());
            case STRING, ENUM -> "\"" + escape(String.valueOf(value)) + "\"";
        };
    }

    /** 浮点格式化：整数值也带 .0，避免读回来变成 int。 */
    static String formatDouble(double d) {
        if (d == Math.rint(d) && !Double.isInfinite(d)) {
            return String.format(Locale.ROOT, "%.1f", d);
        }
        return String.format(Locale.ROOT, "%s", d);
    }

    /**
     * 生成完整配置文件内容。
     *
     * <p>按生效方式分组并加注释，让用户一眼看出哪些改了要重启。
     */
    static String generate(java.util.Map<ConfigKey, Object> values) {
        StringBuilder sb = new StringBuilder();
        sb.append("# xiaozhi-voice 服务端配置\n");
        sb.append("# 改完需重启服务端的项：");
        List<String> restartKeys = new ArrayList<>();
        for (ConfigKey k : ConfigKey.values()) {
            if (k.applyMode() == com.xiaozhi.voice.protocol.data.ApplyMode.RESTART) {
                restartKeys.add(k.key());
            }
        }
        sb.append(String.join(", ", restartKeys)).append("\n");
        sb.append("# 其余项改完立即生效，或在 OP 界面改后自动推送给在线玩家\n\n");

        com.xiaozhi.voice.protocol.data.ApplyMode current = null;
        for (ConfigKey k : ConfigKey.values()) {
            if (k.applyMode() != current) {
                current = k.applyMode();
                sb.append("\n# ── ").append(modeLabel(current)).append(" ──\n");
            }
            sb.append("# ").append(k.description()).append('\n');
            Object v = values.getOrDefault(k, k.defaultValue());
            sb.append(k.key()).append(" = ").append(formatValue(v, k.kind())).append("\n\n");
        }
        return sb.toString();
    }

    private static String modeLabel(com.xiaozhi.voice.protocol.data.ApplyMode mode) {
        return switch (mode) {
            case LIVE -> "实时生效（改完下一帧即生效，无需推送或重启）";
            case PUSH -> "需推送（保存后自动推送给在线玩家）";
            case RESTART -> "需重启服务端";
        };
    }
}
