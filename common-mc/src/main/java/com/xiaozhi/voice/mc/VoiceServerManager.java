package com.xiaozhi.voice.mc;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import com.xiaozhi.voice.protocol.packet.HelloPacket;
import com.xiaozhi.voice.protocol.packet.PlayerStatePacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import com.xiaozhi.voice.server.Authenticator;
import com.xiaozhi.voice.server.ConfigEditor;
import com.xiaozhi.voice.server.PlayerSource;
import com.xiaozhi.voice.server.PlayerStateManager;
import com.xiaozhi.voice.server.PlayerView;
import com.xiaozhi.voice.server.VoiceServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.UUID;

/**
 * 服务端语音管理器（MC 层）。
 *
 * <p>职责：把 Minecraft 的玩家/事件与平台无关的 {@link VoiceServer} 粘起来。
 * <ul>
 *   <li>启动时读配置、开 UDP 端口</li>
 *   <li>处理 MC 通道的握手包（Hello → Welcome + Secret + Config）</li>
 *   <li>配置变更时推送给所有客户端</li>
 *   <li>每 tick 驱动 {@link VoiceServer#tick()}</li>
 * </ul>
 *
 * <p>平台相关的能力通过 {@link McPacketSender} 与 {@link PlayerSource} 注入，
 * 因此本类不依赖具体加载器。
 */
public class VoiceServerManager implements VoiceCommand.ServerContext {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceServerManager.class);

    /** 平台提供的发包能力。 */
    public interface McPacketSender {
        void sendToPlayer(ServerPlayer player, McPacket packet);

        void sendToAll(McPacket packet);
    }

    private final ConfigStore config = new ConfigStore();
    private final Authenticator authenticator = new Authenticator();
    private final PlayerStateManager states = new PlayerStateManager();

    private final McPacketSender sender;
    private final PlayerSource players;

    private VoiceServer voiceServer;
    private Path configPath;
    private volatile boolean running;

    public VoiceServerManager(McPacketSender sender, PlayerSource players) {
        this.sender = sender;
        this.players = players;
    }

    // ── 生命周期 ────────────────────────────────────────────

    /**
     * 服务端启动时调用。
     *
     * @param configDir 配置目录（通常是 {@code config/xiaozhi-voice}）
     */
    public void start(Path configDir) {
        this.configPath = configDir.resolve("server.toml");
        try {
            config.load(configPath);
        } catch (IOException e) {
            LOG.error("读取配置失败，使用默认值: {}", configPath, e);
        }

        voiceServer = new VoiceServer(config, authenticator, states, players);
        try {
            voiceServer.start();
            running = true;
            LOG.info("语音服务启动成功，UDP 端口 {}", voiceServer.boundPort());
        } catch (IOException e) {
            LOG.error("语音服务启动失败（端口可能被占用）", e);
        }
    }

    /** 服务端关闭时调用。 */
    public void stop() {
        running = false;
        if (voiceServer != null) {
            voiceServer.stop();
        }
    }

    /** 每 tick 调用。 */
    public void tick() {
        if (!running || voiceServer == null) {
            return;
        }
        voiceServer.tick();
    }

    public boolean isRunning() {
        return running;
    }

    // ── 玩家事件 ────────────────────────────────────────────

    public void onPlayerJoin(ServerPlayer player) {
        states.register(player.getUUID());
        // 客户端装了 mod 就会主动发 Hello，这里不主动推
    }

    public void onPlayerLeave(ServerPlayer player) {
        states.unregister(player.getUUID());
        if (voiceServer != null) {
            voiceServer.onPlayerLeave(player.getUUID());
        }
    }

    // ── MC 通道包 ───────────────────────────────────────────

    /**
     * 处理客户端发来的包。
     *
     * @return 是否已处理（false 表示包类型未知）
     */
    public boolean handlePacket(ServerPlayer player, McPacket packet) {
        if (packet instanceof HelloPacket hello) {
            handleHello(player, hello);
            return true;
        }
        if (packet instanceof PlayerStatePacket state) {
            states.set(state.playerId(), state.state());
            return true;
        }
        if (packet instanceof GroupPacket group) {
            // 群组功能在 P6 实现，这里先回复未启用
            sender.sendToPlayer(player, GroupPacket.error(
                    group.action(), "群组功能尚未启用"));
            return true;
        }
        return false;
    }

    private void handleHello(ServerPlayer player, HelloPacket hello) {
        if (hello.protocolVersion() != Protocol.VERSION) {
            sender.sendToPlayer(player, ErrorPacket.versionMismatch(
                    Protocol.VERSION, hello.protocolVersion()));
            return;
        }

        if (!config.getBoolean(ConfigKey.ENABLE_GROUPS)) {
            // 群组关闭只影响群组，不影响语音本身
        }

        // 1) 告知语音地址
        sender.sendToPlayer(player, new WelcomePacket(
                Protocol.VERSION,
                voiceServer == null ? config.getInt(ConfigKey.PORT) : voiceServer.boundPort(),
                config.getString(ConfigKey.VOICE_HOST),
                config.getBoolean(ConfigKey.FORCE_VOICE_CHAT)));

        // 2) 下发一次性密钥
        byte[] secret = authenticator.issueSecret(player.getUUID());
        sender.sendToPlayer(player, new SecretPacket(secret));

        // 3) 下发配置快照
        sender.sendToPlayer(player, new ConfigPacket(config.toSnapshot(Protocol.VERSION)));

        LOG.debug("已向 {} 下发语音握手信息", player.getName().getString());
    }

    // ── 推送 ────────────────────────────────────────────────

    /**
     * 把当前配置推送给所有在线客户端。
     *
     * <p>这是"服务端单点配置，客户端自动同步"需求的实现：
     * OP 改完配置后调用这里，所有客户端立刻收到新快照。
     */
    @Override
    public void pushConfigToAll() {
        ConfigSnapshot snapshot = config.toSnapshot(Protocol.VERSION);
        sender.sendToAll(new ConfigPacket(snapshot));
        LOG.info("已推送配置快照给所有在线客户端");
    }

    @Override
    public void saveConfig() throws IOException {
        config.save();
    }

    @Override
    public String statusSummary() {
        if (!running) {
            return "语音服务未运行（启动失败，检查端口是否被占用）";
        }
        int sessions = voiceServer == null ? 0 : voiceServer.sessionCount();
        return "运行中 · UDP " + voiceServer.boundPort()
                + " · 已连接 " + sessions + " 人"
                + " · 最大距离 " + ConfigEditor.displayValue(
                        ConfigKey.MAX_VOICE_DISTANCE, config.get(ConfigKey.MAX_VOICE_DISTANCE));
    }

    @Override
    public ConfigStore config() {
        return config;
    }

    /** 供平台层查询配置（例如客户端握手时）。 */
    public ConfigSnapshot snapshot() {
        return config.toSnapshot(Protocol.VERSION);
    }

    public Authenticator authenticator() {
        return authenticator;
    }

    public PlayerStateManager states() {
        return states;
    }
}
