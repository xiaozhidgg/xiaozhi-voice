package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.data.VoiceGroup;
import com.xiaozhi.voice.protocol.packet.GroupAction;
import com.xiaozhi.voice.protocol.packet.GroupPacket;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** MC 通道与群组逻辑之间的适配：客户端和 UDP 转发状态以服务端成员表为准。 */
public final class GroupService {
    private final GroupManager groups;
    private final PlayerStateManager states;
    private final BooleanSupplier enabled;
    private final BiConsumer<UUID, GroupPacket> send;
    private final Predicate<UUID> inviteCapable;
    private final Consumer<Invitation> notifyInvite;
    private final BiConsumer<UUID, UUID> notifyAcceptedInvite;
    private final LongSupplier clock;
    private final Map<UUID, Invitation> invitations = new HashMap<>();
    private final Map<UUID, Long> lastInvite = new HashMap<>();
    public static final int INVITE_SECONDS = 90;
    private static final int MAX_INVITES = 1024;

    public record Invitation(UUID token, UUID inviter, UUID target, String groupId, String groupName, long expiresAt) { }

    public GroupService(GroupManager groups, PlayerStateManager states,
                        BooleanSupplier enabled, BiConsumer<UUID, GroupPacket> send) {
        this(groups, states, enabled, send, id -> false, invite -> {});
    }

    public GroupService(GroupManager groups, PlayerStateManager states, BooleanSupplier enabled,
                        BiConsumer<UUID, GroupPacket> send, Predicate<UUID> inviteCapable, Consumer<Invitation> notifyInvite) {
        this(groups, states, enabled, send, inviteCapable, notifyInvite, (member, joined) -> {});
    }

    public GroupService(GroupManager groups, PlayerStateManager states,
                        BooleanSupplier enabled, BiConsumer<UUID, GroupPacket> send, Predicate<UUID> inviteCapable,
                        Consumer<Invitation> notifyInvite, BiConsumer<UUID, UUID> notifyAcceptedInvite) {
        this(groups, states, enabled, send, inviteCapable, notifyInvite, notifyAcceptedInvite, System::currentTimeMillis);
    }

    GroupService(GroupManager groups, PlayerStateManager states, BooleanSupplier enabled,
                 BiConsumer<UUID, GroupPacket> send, Predicate<UUID> inviteCapable,
                 Consumer<Invitation> notifyInvite, LongSupplier clock) {
        this(groups, states, enabled, send, inviteCapable, notifyInvite, (member, joined) -> {}, clock);
    }

    GroupService(GroupManager groups, PlayerStateManager states, BooleanSupplier enabled,
                 BiConsumer<UUID, GroupPacket> send, Predicate<UUID> inviteCapable, Consumer<Invitation> notifyInvite,
                 BiConsumer<UUID, UUID> notifyAcceptedInvite, LongSupplier clock) {
        this.groups = groups;
        this.states = states;
        this.enabled = enabled;
        this.send = send;
        this.inviteCapable = inviteCapable;
        this.notifyInvite = notifyInvite;
        this.notifyAcceptedInvite = notifyAcceptedInvite;
        this.clock = clock;
    }

    /** 群组动作和上下线事件均来自 Minecraft 服务端主线程。 */
    public void handle(UUID player, GroupPacket packet) {
        GroupAction action = packet.action();
        if (action != GroupAction.LEAVE && !enabled.getAsBoolean()) {
            send.accept(player, GroupPacket.error(action, "服务端已关闭群组功能"));
            return;
        }
        if (action == GroupAction.LIST) {
            send.accept(player, GroupPacket.listResponse(groups.publicGroups().stream()
                    .sorted(Comparator.comparing(VoiceGroup::name).thenComparing(VoiceGroup::id))
                    .limit(1024).toList()));
            return;
        }

        if (action == GroupAction.INVITE) { invite(player, packet); return; }
        if (action == GroupAction.INVITE_ACCEPT || action == GroupAction.INVITE_DECLINE) {
            reply(player, packet); return;
        }

        VoiceGroup previous = groups.groupOf(player);
        GroupManager.Result result = switch (action) {
            case CREATE -> groups.create(player, packet.groupId(), packet.password(),
                    packet.group() != null && packet.group().open());
            case JOIN -> groups.join(player, packet.groupId(), packet.password());
            case LEAVE -> groups.leave(player);
            case KICK -> packet.targetPlayer() == null
                    ? new GroupManager.Result(false, "未指定目标玩家", null)
                    : groups.kick(player, packet.groupId(), packet.targetPlayer());
            case DISBAND -> groups.disband(player, packet.groupId());
            default -> new GroupManager.Result(false, "不支持此群组操作", null);
        };
        if (!result.success()) {
            send.accept(player, GroupPacket.error(action, result.message()));
            return;
        }
        syncAffected(player, previous, result.group(), true);
    }

    private void invite(UUID player, GroupPacket packet) {
        VoiceGroup group = groups.groupOf(player);
        UUID target = packet.targetPlayer();
        long now = clock.getAsLong();
        invitations.values().removeIf(item -> item.expiresAt() <= now);
        String error = null;
        if (group == null || !group.id().equals(packet.groupId()) || !group.owner().equals(player))
            error = "只有当前群主可以发送邀请";
        else if (target == null || target.equals(player) || !inviteCapable.test(target))
            error = "目标不在线或客户端版本不支持邀请";
        else if (groups.groupOf(target) != null)
            error = "目标玩家已在语音群组中";
        else if (invitations.values().stream().anyMatch(i -> i.target().equals(target) && i.groupId().equals(group.id())))
            error = "这个玩家已经有一条未处理的邀请";
        else if ((lastInvite.containsKey(player) && now - lastInvite.get(player) < 1_000) || invitations.size() >= MAX_INVITES)
            error = "邀请发送过快，请稍后重试";
        if (error != null) {
            send.accept(player, GroupPacket.error(GroupAction.INVITE, error));
            return;
        }
        Invitation invite = new Invitation(UUID.randomUUID(), player, target, group.id(), group.name(), now + INVITE_SECONDS * 1_000L);
        invitations.put(invite.token(), invite);
        lastInvite.put(player, now);
        notifyInvite.accept(invite);
        send.accept(player, GroupPacket.invited(group.id(), target));
    }

    private Invitation validInvite(UUID recipient, String token) {
        if (!enabled.getAsBoolean() || !inviteCapable.test(recipient) || token.length() != 36) return null;
        UUID key;
        try { key = UUID.fromString(token); } catch (IllegalArgumentException ignored) { return null; }
        Invitation invite = invitations.get(key);
        if (invite == null || !recipient.equals(invite.target())) return null;
        VoiceGroup group = groups.groupOf(invite.inviter());
        if (clock.getAsLong() >= invite.expiresAt() || group == null
                || !group.id().equals(invite.groupId()) || !group.owner().equals(invite.inviter())) {
            invitations.remove(key);
            return null;
        }
        return invite;
    }

    public boolean openInvite(UUID recipient, String token) {
        Invitation invite = validInvite(recipient, token);
        if (invite == null) return false;
        send.accept(recipient, GroupPacket.openInvite(invite.token(), invite.inviter(), groups.groupOf(invite.inviter())));
        return true;
    }

    private void reply(UUID recipient, GroupPacket packet) {
        Invitation invite = validInvite(recipient, packet.groupId());
        if (invite == null) {
            send.accept(recipient, GroupPacket.error(packet.action(), "邀请已失效或不属于你"));
            return;
        }
        invitations.remove(invite.token());
        if (packet.action() == GroupAction.INVITE_DECLINE) return;
        GroupManager.Result result = groups.joinInvited(recipient, invite.groupId());
        if (!result.success()) {
            send.accept(recipient, GroupPacket.error(packet.action(), result.message()));
            return;
        }
        VoiceGroup updated = result.group();
        syncAffected(recipient, null, updated, true);
        for (UUID member : updated.members()) {
            if (!member.equals(recipient)) notifyAcceptedInvite.accept(member, recipient);
        }
    }

    /** 离线玩家已从语音状态表注销，只把新归属推给余下成员。 */
    public void onPlayerLeave(UUID player) {
        invitations.values().removeIf(item -> item.target().equals(player) || item.inviter().equals(player));
        lastInvite.remove(player);
        VoiceGroup previous = groups.groupOf(player);
        if (previous == null) {
            return;
        }
        groups.onPlayerLeave(player);
        syncAffected(player, previous, null, false);
    }

    public void syncClient(UUID player) {
        send.accept(player, GroupPacket.update(groups.groupOf(player)));
    }

    private void syncAffected(UUID actor, VoiceGroup previous, VoiceGroup updated, boolean includeActor) {
        Set<UUID> affected = new LinkedHashSet<>();
        if (previous != null) affected.addAll(previous.members());
        if (updated != null) affected.addAll(updated.members());
        if (includeActor) affected.add(actor);
        else affected.remove(actor);
        for (UUID player : affected) {
            VoiceGroup actual = groups.groupOf(player);
            states.setGroup(player, actual == null ? null : actual.id());
            send.accept(player, GroupPacket.update(actual));
        }
    }
}
