package com.xiaozhi.voice.protocol.packet;

import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.data.PlayerVoiceState;

import java.util.UUID;

/**
 * 双向：玩家语音状态变更。
 *
 * <p>客户端上报自己的状态（自己静音了、进群组了），
 * 服务端也会广播别人的状态变化（让客户端知道谁静音了）。
 */
public record PlayerStatePacket(
        UUID playerId,
        PlayerVoiceState state
) implements McPacket {

    @Override
    public String id() {
        return ID_PLAYER_STATE;
    }

    @Override
    public int protocolVersion() {
        return Protocol.VERSION;
    }

    @Override
    public void encode(PacketBuffer buf) {
        buf.writeUuid(playerId);
        state.encode(buf);
    }

    public static PlayerStatePacket decode(PacketBuffer buf) {
        return new PlayerStatePacket(buf.readUuid(), PlayerVoiceState.decode(buf));
    }
}
