package com.xiaozhi.voice.mc;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.data.VoiceGroup;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import com.xiaozhi.voice.protocol.packet.GroupRangePacket;
import com.xiaozhi.voice.protocol.packet.HelloPacket;
import com.xiaozhi.voice.protocol.packet.PlayerStatePacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import com.xiaozhi.voice.server.AdminConfigService;
import com.xiaozhi.voice.server.Authenticator;
import com.xiaozhi.voice.server.ConfigEditor;
import com.xiaozhi.voice.server.GroupManager;
import com.xiaozhi.voice.server.GroupService;
import com.xiaozhi.voice.server.PlayerSource;
import com.xiaozhi.voice.server.PlayerStateManager;
import com.xiaozhi.voice.server.PlayerView;
import com.xiaozhi.voice.server.VoiceHandshake;
import com.xiaozhi.voice.server.VoiceServer;
import net.minecraft.server.level.ServerPlayer;
import io.netty.channel.local.LocalAddress;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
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
    private final AdminConfigService configAdmin = new AdminConfigService(config, this::pushConfigToAll);
    private final Authenticator authenticator = new Authenticator();
    private final PlayerStateManager states = new PlayerStateManager();
    private final Map<UUID, ServerPlayer> online = new HashMap<>();
    private final Map<UUID, VoiceHandshake> handshakes = new HashMap<>();
    private final Set<UUID> inviteCapable = new HashSet<>();
    private final Set<UUID> rangeCapable = new HashSet<>();
    private GroupManager groupManager;
    /** 群组管理器。人数上限随配置变化，所以在 start() 时创建。 */
    private GroupService groups;

    private final McPacketSender sender;
    private final PlayerSource players;

    private VoiceServer voiceServer;
    private Path configPath;
    private volatile boolean running;
    private boolean enforcingHandshake;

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

        groupManager = new GroupManager(() -> config.getInt(ConfigKey.MAX_GROUP_SIZE));
        groups = new GroupService(groupManager,
                states, () -> config.getBoolean(ConfigKey.ENABLE_GROUPS), sender::sendToPlayerById,
                id -> online.containsKey(id) && inviteCapable.contains(id), this::notifyGroupInvitation,
                this::notifyGroupInviteAccepted);
        voiceServer = new VoiceServer(config, authenticator, states, players, groupManager::range);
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
        enforcingHandshake = false;
        online.clear();
        handshakes.clear();
        inviteCapable.clear();
        rangeCapable.clear();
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
        boolean required = config.getBoolean(ConfigKey.FORCE_VOICE_CHAT);
        if (!required && !enforcingHandshake) return;
        enforcingHandshake = required;
        // disconnect 可能同步触发离线事件，先完成遍历再断开。
        var expired = handshakes.entrySet().stream()
                .filter(entry -> entry.getValue().tick(required))
                .map(Map.Entry::getKey).toList();
        for (UUID id : expired) {
            ServerPlayer player = online.get(id);
            if (player != null && player.connection != null && !isLocalOwner(player)) {
                player.connection.disconnect(Component.literal(
                        "此服务器要求安装兼容的小志语音客户端（协议 v" + Protocol.VERSION + "），请安装或更新后重新连接。"));
            }
        }
    }

    public boolean isRunning() {
        return running;
    }

    // ── 玩家事件 ────────────────────────────────────────────

    public void onPlayerJoin(ServerPlayer player) {
        online.put(player.getUUID(), player);
        handshakes.put(player.getUUID(), new VoiceHandshake());
        states.register(player.getUUID());
        // 客户端装了 mod 就会主动发 Hello，这里不主动推
    }

    public void onPlayerLeave(ServerPlayer player) {
        ServerPlayer current = online.get(player.getUUID());
        if (current != null && current.connection != player.connection) return;
        online.remove(player.getUUID());
        handshakes.remove(player.getUUID());
        inviteCapable.remove(player.getUUID());
        rangeCapable.remove(player.getUUID());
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
            states.applyClientReport(player.getUUID(), state.state());
            return true;
        }
        if (packet instanceof AdminConfigPacket.Request request) {
            sender.sendToPlayer(player, configAdmin.handle(canEditVoiceConfig(player), request));
            return true;
        }
        if (packet instanceof GroupRangePacket range) {
            handleGroupRange(player, range);
            return true;
        }
        if (packet instanceof GroupPacket group) {
            if (groups != null) {
                groups.handle(player.getUUID(), group);
            } else {
                sender.sendToPlayer(player, GroupPacket.error(group.action(), "群组功能未初始化"));
            }
            return true;
        }
        return false;
    }

    /** Allow only the local host of an integrated server in addition to the original OP policy. */
    private static boolean canEditVoiceConfig(ServerPlayer player) {
        return player.hasPermissions(2) || isLocalOwner(player);
    }

    private static boolean isLocalOwner(ServerPlayer player) {
        var server = player.getServer();
        return server != null && !server.isDedicatedServer() && player.connection != null
                && player.connection.getRemoteAddress() instanceof LocalAddress
                && server.isSingleplayerOwner(player.getGameProfile());
    }

    private void handleHello(ServerPlayer player, HelloPacket hello) {
        UUID id = player.getUUID();
        VoiceHandshake handshake = handshakes.get(id);
        if (handshake == null || online.get(id).connection != player.connection) return;
        if (!handshake.acceptHello(hello.protocolVersion())) {
            sender.sendToPlayer(player, ErrorPacket.versionMismatch(
                    Protocol.VERSION, hello.protocolVersion()));
            return;
        }

        if ((hello.capabilities() & HelloPacket.CAP_GROUP_INVITES) != 0) inviteCapable.add(player.getUUID());
        else inviteCapable.remove(player.getUUID());
        if (hello.supports(HelloPacket.CAP_GROUP_RANGE)) rangeCapable.add(player.getUUID());
        else rangeCapable.remove(player.getUUID());

        // 1) 告知语音地址
        sender.sendToPlayer(player, new WelcomePacket(
                Protocol.VERSION,
                config.advertisedVoicePort(activeVoicePort()),
                config.getString(ConfigKey.VOICE_HOST),
                config.getBoolean(ConfigKey.FORCE_VOICE_CHAT), true, true, true, true));

        // 2) 下发一次性密钥
        byte[] secret = authenticator.issueSecret(player.getUUID());
        sender.sendToPlayer(player, new SecretPacket(secret));

        // 3) 下发配置快照
        sender.sendToPlayer(player, new ConfigPacket(snapshot()));

        if (groups != null) {
            groups.syncClient(player.getUUID());
        }

        LOG.debug("已向 {} 下发语音握手信息", player.getName().getString());
    }

    private void handleGroupRange(ServerPlayer player, GroupRangePacket request) {
        UUID id = player.getUUID();
        if (!rangeCapable.contains(id) || request.action() == GroupRangePacket.Action.STATE) return;
        VoiceGroup group = groupManager == null ? null : groupManager.groupOf(id);
        if (group == null || !group.id().equals(request.groupId()) || !config.getBoolean(ConfigKey.ENABLE_GROUPS)) {
            sender.sendToPlayer(player, new GroupRangePacket(GroupRangePacket.Action.STATE, request.groupId(), 0, "当前不在这个群组中"));
            return;
        }
        if (request.action() == GroupRangePacket.Action.SET && !groupManager.setRange(id, group.id(), request.distance())) {
            sender.sendToPlayer(player, new GroupRangePacket(GroupRangePacket.Action.STATE, group.id(), groupManager.range(group.id()),
                    "只有群主可以设置有效的接收距离"));
            return;
        }
        var value = new GroupRangePacket(GroupRangePacket.Action.STATE, group.id(), groupManager.range(group.id()), "");
        if (request.action() == GroupRangePacket.Action.READ) sender.sendToPlayer(player, value);
        else for (UUID member : group.members()) if (rangeCapable.contains(member)) sender.sendToPlayerById(member, value);
    }

    private void notifyGroupInvitation(GroupService.Invitation invite) {
        ServerPlayer target = online.get(invite.target());
        ServerPlayer from = online.get(invite.inviter());
        if (target == null || from == null) return;
        var button = Component.translatable("screen.xiaozhi_voice.invite.open")
                .withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/" + VoiceCommand.INVITE_LINK + " " + invite.token())));
        target.sendSystemMessage(Component.translatable("screen.xiaozhi_voice.invite.chat",
                from.getName().getString(), invite.groupName(), button));
    }

    private void notifyGroupInviteAccepted(UUID memberId, UUID joinedId) {
        ServerPlayer joined = online.get(joinedId);
        if (joined == null || joined.getServer() == null) return;
        var players = joined.getServer().getPlayerList();
        var recipient = players.getPlayer(memberId);
        var player = players.getPlayer(joinedId);
        if (recipient == null || player == null) return;
        recipient.sendSystemMessage(Component.translatableWithFallback(
                "screen.xiaozhi_voice.invite.member_joined", "%s 已接受邀请并加入语音群组。", player.getName().getString()));
    }

    @Override public boolean openGroupInvite(ServerPlayer player, String token) {
        return groups != null && groups.openInvite(player.getUUID(), token);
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
        ConfigPacket packet = new ConfigPacket(snapshot());
        handshakes.forEach((id, handshake) -> {
            if (handshake.compatible()) sender.sendToPlayerById(id, packet);
        });
        LOG.info("已推送配置快照给已完成语音握手的客户端");
    }

    @Override
    public AdminConfigService configAdmin() {
        return configAdmin;
    }

    @Override
    public String statusSummary() {
        if (!running) {
            return "语音服务未运行（启动失败，检查端口是否被占用）";
        }
        int sessions = voiceServer == null ? 0 : voiceServer.sessionCount();
        return "运行中 · UDP " + voiceServer.boundPort()
                + " · 对外端口 " + config.advertisedVoicePort(activeVoicePort())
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
        return config.toSnapshot(Protocol.VERSION, activeVoicePort());
    }

    private int activeVoicePort() {
        return running && voiceServer != null ? voiceServer.boundPort() : config.getInt(ConfigKey.PORT);
    }

    public Authenticator authenticator() {
        return authenticator;
    }

    public PlayerStateManager states() {
        return states;
    }
}
