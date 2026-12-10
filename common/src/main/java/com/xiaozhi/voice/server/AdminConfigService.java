package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ApplyMode;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket.Action;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket.Request;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket.Response;

import java.io.IOException;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/** 命令和配置界面的共享写入逻辑，由 Minecraft 服务端主线程调用。 */
public final class AdminConfigService {
    private static final Logger LOG = Logger.getLogger(AdminConfigService.class.getName());
    private final ConfigStore config;
    private final Runnable push;

    public AdminConfigService(ConfigStore config, Runnable push) {
        this.config = config;
        this.push = push;
    }

    public Response handle(boolean canEdit, Request request) {
        if (!canEdit) return error(request, "只有 OP 或本地单人世界房主可以查看和修改服务端语音配置");
        try {
            if (request.action() != Action.READ) {
                ConfigKey key = ConfigKey.byKey(request.key());
                if (key == null) return error(request, "未知配置项");
                switch (request.action()) {
                    case SET -> set(key, request.value());
                    case RESET -> reset(key);
                    default -> throw new IllegalStateException("未处理的配置操作");
                }
            }
            Map<String, String> values = new LinkedHashMap<>();
            for (ConfigKey key : ConfigKey.values()) values.put(key.key(), config.getString(key));
            return new Response(request.requestId(), values, "");
        } catch (IllegalArgumentException ex) {
            return error(request, ex.getMessage());
        } catch (IOException ex) {
            LOG.log(Level.WARNING, "保存语音配置失败", ex);
            return error(request, "保存配置失败，请检查服务端日志");
        }
    }

    public boolean set(ConfigKey key, String raw) throws IOException {
        return change(key, parse(key, raw));
    }

    public boolean reset(ConfigKey key) throws IOException {
        return change(key, key.defaultValue());
    }

    public void resetAll() throws IOException {
        Map<ConfigKey, Object> defaults = new EnumMap<>(ConfigKey.class);
        for (ConfigKey key : ConfigKey.values()) defaults.put(key, key.defaultValue());
        config.applySaved(defaults);
        push.run();
    }

    private boolean change(ConfigKey key, Object value) throws IOException {
        boolean changed = config.applySaved(Map.of(key, value));
        if (changed && key.applyMode() == ApplyMode.PUSH) push.run();
        return changed;
    }

    private static Object parse(ConfigKey key, String raw) {
        if (raw.length() > 255 || raw.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("配置值过长或包含控制字符");
        }
        String value = raw.trim();
        try {
            return switch (key.kind()) {
                case BOOLEAN -> switch (value.toLowerCase(Locale.ROOT)) {
                    case "true", "on", "是", "开" -> true;
                    case "false", "off", "否", "关" -> false;
                    default -> throw new IllegalArgumentException("请使用开/关或 true/false");
                };
                case INT -> Integer.parseInt(value);
                case DOUBLE -> Double.parseDouble(value);
                case STRING, ENUM -> value;
            };
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key.displayName() + "需要有效的数值");
        }
    }

    private static Response error(Request request, String message) {
        return new Response(request.requestId(), Map.of(), message);
    }
}
