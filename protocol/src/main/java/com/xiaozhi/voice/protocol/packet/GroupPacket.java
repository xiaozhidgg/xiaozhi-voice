package com.xiaozhi.voice.protocol.packet;

import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.data.VoiceGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * 双向：群组操作。
 *
 * <p>用一个包承载所有群组动作，靠 {@link GroupAction} 区分。
 * 这样 MC 通道只需注册一个包类型，简化平台适配代码。
 */
public record GroupPacket(
        GroupAction action,
        /** 目标群组 ID，创建时可空。 */
        String groupId,
        /** 加入时的密码，无密码为空串。 */
        String password,
        /** 目标玩家（邀请/踢人），其他操作为 null。 */
        java.util.UUID targetPlayer,
        /** 群组详情，仅 CREATE/UPDATE/LIST 的响应携带。 */
        VoiceGroup group,
        /** 群组列表，仅 LIST 响应携带。 */
        List<VoiceGroup> groups,
        /** 错误消息，成功时为空串。 */
        String error
) implements McPacket {

    @Override
    public String id() {
        return ID_GROUP;
    }

    @Override
    public int protocolVersion() {
        return Protocol.VERSION;
    }

    // ── 便捷构造 ────────────────────────────────────────────

    public static GroupPacket create(String name, String password, boolean open) {
        // CREATE 时 groupId 字段承载"群组名"，服务端生成 ID 后通过 UPDATE 回传。
        // （曾把 name 丢掉导致创建的群组永远叫"未命名群组"）
        return new GroupPacket(GroupAction.CREATE, name, password, null,
                new com.xiaozhi.voice.protocol.data.VoiceGroup(
                        "", name, java.util.UUID.randomUUID(), !password.isEmpty(),
                        java.util.List.of(), open),
                List.of(), "");
    }

    public static GroupPacket join(String groupId, String password) {
        return new GroupPacket(GroupAction.JOIN, groupId, password, null, null, List.of(), "");
    }

    public static GroupPacket leave() {
        return new GroupPacket(GroupAction.LEAVE, "", "", null, null, List.of(), "");
    }

    public static GroupPacket list() {
        return new GroupPacket(GroupAction.LIST, "", "", null, null, List.of(), "");
    }

    public static GroupPacket invite(String groupId, java.util.UUID target) {
        return new GroupPacket(GroupAction.INVITE, groupId, "", target, null, List.of(), "");
    }

    public static GroupPacket invited(String groupId, java.util.UUID target) {
        return new GroupPacket(GroupAction.INVITE_SENT, groupId, "", target, null, List.of(), "");
    }

    public static GroupPacket openInvite(java.util.UUID token, java.util.UUID inviter, VoiceGroup group) {
        return new GroupPacket(GroupAction.INVITE_OPEN, token.toString(), "", inviter, group, List.of(), "");
    }

    public static GroupPacket replyInvite(String token, boolean accept) {
        return new GroupPacket(accept ? GroupAction.INVITE_ACCEPT : GroupAction.INVITE_DECLINE, token, "", null, null, List.of(), "");
    }

    public static GroupPacket kick(String groupId, java.util.UUID target) {
        return new GroupPacket(GroupAction.KICK, groupId, "", target, null, List.of(), "");
    }

    public static GroupPacket disband(String groupId) {
        return new GroupPacket(GroupAction.DISBAND, groupId, "", null, null, List.of(), "");
    }

    public static GroupPacket listResponse(List<VoiceGroup> groups) {
        return new GroupPacket(GroupAction.LIST, "", "", null, null, List.copyOf(groups), "");
    }

    /** 服务端发给每位玩家自己的当前群组，null 表示不在群组。 */
    public static GroupPacket update(VoiceGroup group) {
        return new GroupPacket(GroupAction.UPDATE, group == null ? "" : group.id(),
                "", null, group, List.of(), "");
    }

    public static GroupPacket error(GroupAction action, String message) {
        return new GroupPacket(action, "", "", null, null, List.of(), message);
    }

    public boolean isError() {
        return !error.isEmpty();
    }

    // ── 编解码 ──────────────────────────────────────────────

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeString(action.name());
        buf.writeString(groupId);
        buf.writeString(password);
        buf.writeBoolean(targetPlayer != null);
        if (targetPlayer != null) {
            buf.writeUuid(targetPlayer);
        }
        buf.writeBoolean(group != null);
        if (group != null) {
            group.encode(buf);
        }
        buf.writeVarInt(groups.size());
        for (VoiceGroup g : groups) {
            g.encode(buf);
        }
        buf.writeString(error);
    }

    public static GroupPacket decode(PacketBuffer buf) {
        GroupAction action;
        try {
            action = GroupAction.valueOf(buf.readString());
        } catch (IllegalArgumentException e) {
            throw new com.xiaozhi.voice.protocol.ProtocolException("未知群组操作");
        }
        String groupId = buf.readString();
        String password = buf.readString();
        java.util.UUID target = buf.readBoolean() ? buf.readUuid() : null;
        VoiceGroup group = buf.readBoolean() ? VoiceGroup.decode(buf) : null;

        int count = buf.readVarInt();
        if (count < 0 || count > 1024) {
            throw new com.xiaozhi.voice.protocol.ProtocolException("群组列表过长: " + count);
        }
        List<VoiceGroup> groups = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            groups.add(VoiceGroup.decode(buf));
        }
        String error = buf.readString();
        return new GroupPacket(action, groupId, password, target, group, List.copyOf(groups), error);
    }
}
