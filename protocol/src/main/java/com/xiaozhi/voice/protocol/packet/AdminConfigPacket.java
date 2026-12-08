package com.xiaozhi.voice.protocol.packet;

import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.ProtocolException;

import java.util.LinkedHashMap;
import java.util.Map;

/** OP 配置界面的专用请求/应答；不进入聊天命令。 */
public sealed interface AdminConfigPacket extends McPacket
        permits AdminConfigPacket.Request, AdminConfigPacket.Response {
    enum Action { READ, SET, RESET }

    @Override
    default String id() { return ID_ADMIN_CONFIG; }

    @Override
    default int protocolVersion() { return Protocol.VERSION; }

    record Request(int requestId, Action action, String key, String value) implements AdminConfigPacket {
        @Override
        public void encode(PacketBuffer buf) {
            buf.writeBoolean(false).writeVarInt(requestId).writeString(action.name())
                    .writeString(key).writeString(value);
        }
    }

    /** 出错时不携带配置值，权限不足也只返回错误。 */
    record Response(int requestId, Map<String, String> values, String error) implements AdminConfigPacket {
        public Response {
            values = Map.copyOf(values);
        }

        @Override
        public void encode(PacketBuffer buf) {
            buf.writeBoolean(true).writeVarInt(requestId).writeString(error).writeVarInt(values.size());
            values.forEach((key, value) -> buf.writeString(key).writeString(value));
        }
    }

    static AdminConfigPacket decode(PacketBuffer buf) {
        boolean response = buf.readBoolean();
        int id = buf.readVarInt();
        if (!response) {
            Action action;
            try {
                action = Action.valueOf(buf.readString());
            } catch (IllegalArgumentException ex) {
                throw new ProtocolException("未知的配置界面操作");
            }
            return new Request(id, action, buf.readString(), buf.readString());
        }
        String error = buf.readString();
        int size = buf.readVarInt();
        if (size < 0 || size > 64) throw new ProtocolException("配置项数量超限");
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) values.put(buf.readString(), buf.readString());
        return new Response(id, values, error);
    }
}
