package com.xiaozhi.voice.protocol.packet;

import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.PacketBuffer;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;

/**
 * 服务端 → 客户端：配置快照。
 *
 * <p>两个时机下发：玩家进服时（初始配置）、OP 改动需推送的配置项后（增量更新）。
 * 客户端收到后整体替换本地快照。
 */
public record ConfigPacket(ConfigSnapshot snapshot) implements McPacket {

    @Override
    public String id() {
        return ID_CONFIG;
    }

    @Override
    public int protocolVersion() {
        return Protocol.VERSION;
    }

    @Override
    public void encode(PacketBuffer buf) {
        snapshot.encode(buf);
    }

    public static ConfigPacket decode(PacketBuffer buf) {
        return new ConfigPacket(ConfigSnapshot.decode(buf));
    }
}
