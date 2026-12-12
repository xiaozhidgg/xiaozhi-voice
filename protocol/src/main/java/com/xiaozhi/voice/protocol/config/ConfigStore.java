package com.xiaozhi.voice.protocol.config;

import com.xiaozhi.voice.protocol.data.ApplyMode;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.data.ValueKind;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 服务端配置存储。
 *
 * <p>本项目的核心需求之一就是**热重载**，实现方式是：
 * 所有值放在 {@link ConcurrentHashMap} 里，服务端每次要读配置时都调用
 * {@link #get} 而不是缓存副本。这样 {@link #set} 之后立刻对所有读取方可见，
 * 不需要重启、也不需要重载整个文件。
 *
 * <p>文件只是持久化载体，运行时以内存值为主。这带来一个取舍：
 * 用户直接改文件后必须调用 {@link #reload()} 才生效（或者重启），
 * 不会自动监听文件变化——文件监听在不同平台行为不一致，且容易在
 * 编辑器保存时读到半个文件。
 */
public class ConfigStore {

    private static final Logger LOG = Logger.getLogger(ConfigStore.class.getName());

    private final Map<ConfigKey, Object> values = new ConcurrentHashMap<>();
    private final List<ChangeListener> listeners = new CopyOnWriteArrayList<>();
    private Path filePath;

    /** 配置变更监听。 */
    @FunctionalInterface
    public interface ChangeListener {
        /**
         * @param key      变更的配置项
         * @param oldValue 旧值
         * @param newValue 新值
         */
        void onChange(ConfigKey key, Object oldValue, Object newValue);
    }

    public ConfigStore() {
        resetToDefaults();
    }

    /** 全部恢复默认值（不写文件）。 */
    public void resetToDefaults() {
        values.clear();
        for (ConfigKey k : ConfigKey.values()) {
            values.put(k, k.defaultValue());
        }
    }

    // ── 读取 ────────────────────────────────────────────────

    /** 读配置值。实时生效的关键——调用方每次都现读，不缓存。 */
    @SuppressWarnings("unchecked")
    public <T> T get(ConfigKey key) {
        return (T) values.getOrDefault(key, key.defaultValue());
    }

    public int getInt(ConfigKey key) {
        return ((Number) get(key)).intValue();
    }

    public double getDouble(ConfigKey key) {
        return ((Number) get(key)).doubleValue();
    }

    public boolean getBoolean(ConfigKey key) {
        return (Boolean) get(key);
    }

    public String getString(ConfigKey key) {
        Object v = get(key);
        return v == null ? "" : String.valueOf(v);
    }

    // ── 写入 ────────────────────────────────────────────────

    /**
     * 设置配置值。
     *
     * <p>会校验类型与范围，校验失败抛 {@link IllegalArgumentException}。
     * 值未变化时不触发监听器，避免无意义的推送。
     *
     * @return 是否真的改变了值
     */
    public boolean set(ConfigKey key, Object value) {
        Object normalized = key.validate(value);
        Object old = values.put(key, normalized);
        if (old != null && old.equals(normalized)) {
            return false;
        }
        notifyChanged(key, old, normalized);
        return true;
    }

    /** 恢复单项默认值。 */
    public boolean reset(ConfigKey key) {
        return set(key, key.defaultValue());
    }

    private void notifyChanged(ConfigKey key, Object oldValue, Object newValue) {
        for (ChangeListener l : listeners) {
            try {
                l.onChange(key, oldValue, newValue);
            } catch (RuntimeException e) {
                // 一个监听器出错不能影响其他监听器
                LOG.log(Level.WARNING, "配置监听器异常: " + key.key(), e);
            }
        }
    }

    public void addListener(ChangeListener listener) {
        listeners.add(listener);
    }

    public void removeListener(ChangeListener listener) {
        listeners.remove(listener);
    }

    // ── 文件读写 ────────────────────────────────────────────

    /**
     * 从文件加载。文件不存在时生成默认配置文件。
     *
     * @return 被跳过的非法行数（0 表示全部解析成功）
     */
    public int load(Path path) throws IOException {
        this.filePath = path;
        if (!Files.exists(path)) {
            Files.createDirectories(path.getParent());
            save();
            LOG.info("已生成默认配置: " + path);
            return 0;
        }

        String content = Files.readString(path, StandardCharsets.UTF_8);
        Toml.Result result = Toml.parse(content);

        // 在临时表里处理缺省值，避免 UDP 线程在重载期间读到短暂开启的群组开关。
        Map<ConfigKey, Object> next = new EnumMap<>(ConfigKey.class);
        for (ConfigKey key : ConfigKey.values()) next.put(key, key.defaultValue());
        int applied = 0;
        for (Map.Entry<String, Object> e : result.values().entrySet()) {
            ConfigKey key = ConfigKey.byKey(e.getKey());
            if (key == null) {
                LOG.warning("配置项未知，已忽略: " + e.getKey());
                continue;
            }
            try {
                next.put(key, key.validate(coerce(e.getValue(), key.kind())));
                applied++;
            } catch (RuntimeException ex) {
                LOG.warning("配置项 " + e.getKey() + " 值非法（" + e.getValue()
                        + "），使用默认值 " + key.defaultValue() + "：" + ex.getMessage());
            }
        }
        LOG.info("已加载配置 " + applied + " 项"
                + (result.skippedLines() > 0 ? "，跳过 " + result.skippedLines() + " 行" : ""));

        // 回写一次，把新增的配置项补进文件，方便用户看到全部可选项
        writeSnapshot(path, next);
        values.putAll(next);
        return result.skippedLines();
    }

    /**
     * TOML 解析出的值类型可能与配置项声明的类型不一致
     * （如 {@code 48} 解析成 int 但配置项是 double），这里做一次收敛。
     */
    private static Object coerce(Object raw, ValueKind kind) {
        return switch (kind) {
            case DOUBLE -> raw instanceof Number n ? n.doubleValue() : raw;
            case INT -> raw instanceof String s ? Integer.parseInt(s.trim()) : raw;
            case BOOLEAN -> raw instanceof Boolean b ? b
                    : raw instanceof String s ? Boolean.parseBoolean(s.trim()) : raw;
            case STRING, ENUM -> String.valueOf(raw);
        };
    }

    /** 写回文件。未指定路径时抛异常。 */
    public void save() throws IOException {
        if (filePath == null) {
            throw new IOException("未指定配置文件路径");
        }
        save(filePath);
    }

    public void save(Path path) throws IOException {
        writeSnapshot(path, values);
    }

    /** 服务端主线程：先落盘，再更新运行值、触发监听；写盘失败保留旧值。 */
    public boolean applySaved(Map<ConfigKey, Object> changes) throws IOException {
        Map<ConfigKey, Object> next = asMap();
        Map<ConfigKey, Object> updates = new EnumMap<>(ConfigKey.class);
        changes.forEach((key, value) -> {
            Object normalized = key.validate(value);
            if (!normalized.equals(next.put(key, normalized))) updates.put(key, normalized);
        });
        if (updates.isEmpty()) return false;
        if (filePath == null) throw new IOException("未指定配置文件路径");
        writeSnapshot(filePath, next);
        updates.forEach(this::set);
        return true;
    }

    private static void writeSnapshot(Path path, Map<ConfigKey, Object> snapshot) throws IOException {
        Path target = path.toAbsolutePath();
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "xiaozhi-voice-", ".toml.tmp");
        try {
            Files.writeString(temp, Toml.generate(snapshot), StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** 重新读文件（热重载配置文件用）。 */
    public void reload() throws IOException {
        if (filePath == null) {
            throw new IOException("未指定配置文件路径");
        }
        load(filePath);
        // reload 时通知所有项"可能变了"，让上层统一推送一次
        for (ConfigKey k : ConfigKey.values()) {
            notifyChanged(k, null, values.get(k));
        }
    }

    public Path filePath() {
        return filePath;
    }

    // ── 快照 ────────────────────────────────────────────────

    /** 生成下发给客户端的配置快照。 */
    public ConfigSnapshot toSnapshot(int protocolVersion) {
        return toSnapshot(protocolVersion, getInt(ConfigKey.PORT));
    }

    /** 指定公网端口时只改变客户端连接目标，否则公布实际监听端口。 */
    public int advertisedVoicePort(int activePort) {
        int publicPort = getInt(ConfigKey.VOICE_PUBLIC_PORT);
        return publicPort == 0 ? activePort : publicPort;
    }

    /** 不把尚未重启生效的本机监听端口告知在线客户端。 */
    public ConfigSnapshot toSnapshot(int protocolVersion, int activePort) {
        return new ConfigSnapshot(
                protocolVersion,
                advertisedVoicePort(activePort),
                getString(ConfigKey.VOICE_HOST),
                getDouble(ConfigKey.MAX_VOICE_DISTANCE),
                getDouble(ConfigKey.WHISPER_DISTANCE),
                getDouble(ConfigKey.BROADCAST_RANGE),
                getString(ConfigKey.CODEC),
                getInt(ConfigKey.MTU_SIZE),
                getBoolean(ConfigKey.ENABLE_GROUPS),
                getBoolean(ConfigKey.ALLOW_RECORDING),
                getInt(ConfigKey.KEEP_ALIVE),
                getBoolean(ConfigKey.SPECTATOR_INTERACTION),
                getBoolean(ConfigKey.FORCE_VOICE_CHAT),
                getBoolean(ConfigKey.ALLOW_PINGS),
                getString(ConfigKey.ATTENUATION_MODEL),
                getString(ConfigKey.ACTIVATION_MODE),
                getBoolean(ConfigKey.VOICE_AUTO_DETECT_ON_FAILURE));
    }

    /** 按生效方式筛出配置项，用于决定改完后要不要推送。 */
    public List<ConfigKey> keysWithMode(ApplyMode mode) {
        List<ConfigKey> out = new ArrayList<>();
        for (ConfigKey k : ConfigKey.values()) {
            if (k.applyMode() == mode) {
                out.add(k);
            }
        }
        return out;
    }

    /** 全部值（只读副本，调试用）。 */
    public Map<ConfigKey, Object> asMap() {
        return new EnumMap<>(values);
    }
}
