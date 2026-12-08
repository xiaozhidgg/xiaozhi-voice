package com.xiaozhi.voice.protocol.packet;

import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.ProtocolException;

/** Per-group receive range. Zero denotes unlimited. */
public record GroupRangePacket(Action action, String groupId, int distance, String error) implements McPacket {
    public static final int MIN = 5, MAX = 512, UNLIMITED = 0;
    public enum Action { READ, SET, STATE }
    public static boolean valid(int value) { return value == UNLIMITED || value >= MIN && value <= MAX; }
    @Override public String id() { return ID_GROUP_RANGE; }
    @Override public int protocolVersion() { return Protocol.VERSION; }
    @Override public void encode(PacketBuffer b) {
        b.writeString(action.name()); b.writeString(groupId); b.writeVarInt(distance); b.writeString(error);
    }
    public static GroupRangePacket decode(PacketBuffer b) {
        Action a;
        try { a = Action.valueOf(b.readString()); }
        catch (IllegalArgumentException e) { throw new ProtocolException("未知群组距离操作"); }
        return new GroupRangePacket(a, b.readString(), b.readVarInt(), b.readString());
    }
}
