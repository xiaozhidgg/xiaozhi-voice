package com.xiaozhi.voice.protocol.data;

import com.xiaozhi.voice.protocol.PacketBuffer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 语音群组。
 *
 * <p>群组内的成员无视距离互相可听，用于小队协作。
 */
public record VoiceGroup(
        /** 群组唯一 ID（短字符串，便于玩家口头分享）。 */
        String id,
        String name,
        /** 创建者 UUID。 */
        UUID owner,
        /** 是否设了密码。 */
        boolean passwordProtected,
        List<UUID> members,
        /** 是否公开（公开群组可被搜索加入）。 */
        boolean open
) {

    public void encode(PacketBuffer buf) {
        buf.writeString(id);
        buf.writeString(name);
        buf.writeUuid(owner);
        buf.writeBoolean(passwordProtected);
        buf.writeBoolean(open);
        buf.writeVarInt(members.size());
        for (UUID m : members) {
            buf.writeUuid(m);
        }
    }

    public static VoiceGroup decode(PacketBuffer buf) {
        String id = buf.readString();
        String name = buf.readString();
        UUID owner = buf.readUuid();
        boolean pw = buf.readBoolean();
        boolean open = buf.readBoolean();
        int count = buf.readVarInt();
        if (count < 0 || count > 1024) {
            throw new com.xiaozhi.voice.protocol.ProtocolException("群组成员数非法: " + count);
        }
        List<UUID> members = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            members.add(buf.readUuid());
        }
        return new VoiceGroup(id, name, owner, pw, List.copyOf(members), open);
    }
}
