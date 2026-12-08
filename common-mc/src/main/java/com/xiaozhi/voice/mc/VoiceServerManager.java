package com.xiaozhi.voice.mc;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.data.VoiceGroup;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.GroupAction;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import com.xiaozhi.voice.protocol.packet.HelloPacket;
import com.xiaozhi.voice.protocol.packet.PlayerStatePacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import com.xiaozhi.voice.server.Authenticator;
import com.xiaozhi.voice.server.ConfigEditor;
import com.xiaozhi.voice.server.GroupManager;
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
import java.util.List;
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

        /** 按 UUID 发送，玩家不在线时静默忽略。群组广播需要。 */
        void sendToPlayerById(UUID playerId, McPacket packet);

        void sendToAll(McPacket packet);
    }

    private final ConfigStore config = new ConfigStore();
    private final Authenticator authenticator = new Authenticator();
    private final PlayerStateManager states = new PlayerStateManager();
    /** 群组管理器。人数上限随配置变化，所以在 start() 时创建。 */
    private GroupManager groups;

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

        groups = new GroupManager(config.getInt(ConfigKey.MAX_GROUP_SIZE));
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
        if (groups != null) {
            groups.onPlayerLeave(player.getUUID());
        }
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
            handleGroup(player, group);
            return true;
        }
        return false;
    }

    /**
     * 处理群组操作。
     *
     * <p>成功后要同步两处状态：
     * <ul>
     *   <li>{@link GroupManager}：群组本身</li>
     *   <li>{@link PlayerStateManager}：玩家的 groupId（转发音频时要用）</li>
     * </ul>
     * 只更新一处会导致"能加入群组但音频不走群组"的诡异问题。
     */
    private void handleGroup(ServerPlayer player, GroupPacket packet) {
        UUID uuid = player.getUUID();
        GroupManager.Result result = applyGroupAction(
                uuid, packet.action(), packet.groupId(), packet.password(),
                packet.targetPlayer(),
                packet.group() != null && packet.group().open());

        if (!result.success()) {
            sender.sendToPlayer(player, GroupPacket.error(packet.action(), result.message()));
            return;
        }

        // 状态同步与成员广播已由 applyGroupAction 完成，这里只需回复请求者
        if (packet.action() == GroupAction.LIST) {
            sender.sendToPlayer(player, new GroupPacket(
                    GroupAction.LIST, "", "", null, null,
                    groups.publicGroups(), ""));
            return;
        }

        sender.sendToPlayer(player, new GroupPacket(
                GroupAction.UPDATE, "", "", null, result.group(), List.of(), ""));
        LOG.debug("玩家 {} 执行群组操作 {}", player.getName().getString(), packet.action());
    }

    /**
     * 执行一次群组动作。
     *
     * <p>网络包和命令都走这里，保证两条路径行为一致
     * （否则会出现"命令能做但界面做不到"的偏差）。
     *
     * @param open 仅 CREATE 使用，表示是否公开群组
     */
    public GroupManager.Result applyGroupAction(UUID playerId, GroupAction action,
                                                String groupId, String password,
                                                UUID target, boolean open) {
        if (!config.getBoolean(ConfigKey.ENABLE_GROUPS)) {
            return new GroupManager.Result(false, "服务端已关闭群组功能", null);
        }
        if (groups == null) {
            return new GroupManager.Result(false, "群组功能未初始化", null);
        }

        GroupManager.Result result = switch (action) {
            case CREATE -> groups.create(playerId, groupId, password, open);
            case JOIN -> groups.join(playerId, groupId, password);
            case LEAVE -> groups.leave(playerId);
            case KICK -> target == null
                    ? new GroupManager.Result(false, "未指定目标玩家", null)
                    : groups.kick(playerId, groupId, target);
            case DISBAND -> groups.disband(playerId, groupId);
            case LIST -> new GroupManager.Result(true, "", null);
            case INVITE, UPDATE -> new GroupManager.Result(false, "该动作由服务端发起", null);
        };

        if (result.success()) {
            syncGroupState(playerId);
            if (result.group() != null) {
                for (UUID member : result.group().members()) {
                    if (!member.equals(playerId)) {
                        syncGroupState(member);
                    }
                }
                // 通知所有成员群组状态变了（成员列表/群主可能有变）
                broadcastGroupUpdate(result.group());
            }
        }
        return result;
    }

    /** 把群组状态推给所有成员。 */
    private void broadcastGroupUpdate(VoiceGroup group) {
        GroupPacket update = new GroupPacket(
                GroupAction.UPDATE, "", "", null, group, List.of(), "");
        for (UUID member : group.members()) {
            sender.sendToPlayerById(member, update);
        }
    }

    /** 把群组归属同步到玩家状态（语音转发靠它判断同组）。 */
    private void syncGroupState(UUID playerId) {
        if (groups == null) {
            return;
        }
        VoiceGroup g = groups.groupOf(playerId);
        states.setGroup(playerId, g == null ? null : g.id());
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

    @Override
    public GroupManager.Result groupAction(UUID playerId, GroupAction action,
                                           String groupId, String password,
                                           UUID target, boolean open) {
        return applyGroupAction(playerId, action, groupId, password, target, open);
    }

    @Override
    public VoiceGroup groupOf(UUID playerId) {
        return groups == null ? null : groups.groupOf(playerId);
    }

    @Override
    public List<VoiceGroup> publicGroups() {
        return groups == null ? List.of() : groups.publicGroups();
    }

    @Override
    public GroupManager.Result disbandGroup(UUID playerId, String groupId) {
        // 解散会让所有成员失去归属，需要先收集成员再执行
        VoiceGroup group = groups == null ? null : groups.get(groupId);
        List<UUID> members = group == null ? List.of() : List.copyOf(group.members());

        GroupManager.Result r = applyGroupAction(playerId,
                GroupAction.DISBAND, groupId, "", null, false);

        if (r.success()) {
            for (UUID m : members) {
                syncGroupState(m);
            }
        }
        return r;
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
