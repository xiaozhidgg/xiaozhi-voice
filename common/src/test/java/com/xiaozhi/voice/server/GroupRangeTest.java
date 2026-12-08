package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.packet.GroupRangePacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class GroupRangeTest {
    @Test void onlyOwnerCanSetRangeAndItSurvivesMemberChanges() {
        var group = new GroupManager(8);
        UUID owner = UUID.randomUUID(), member = UUID.randomUUID();
        String id = group.create(owner, "test", "", true).group().id();
        assertEquals(0, group.range(id));
        assertFalse(group.setRange(owner, id, 4));
        assertFalse(group.setRange(owner, id, 513));
        assertTrue(group.setRange(owner, id, 5));
        assertTrue(group.join(member, id, "").success());
        assertEquals(5, group.range(id));
        assertFalse(group.setRange(member, id, 512));
        assertTrue(group.leave(owner).success());
        assertEquals(5, group.range(id));
        assertTrue(group.setRange(member, id, 0));
    }

    @Test void rangeExtensionDoesNotRequireNewProtocolVersion() {
        var packet = new GroupRangePacket(GroupRangePacket.Action.SET, "TEST", 512, "");
        assertEquals(packet, McCodec.decode(McCodec.encode(packet)));
        var legacy = new WelcomePacket(Protocol.VERSION, 63102, "", false, true, true);
        assertFalse(((WelcomePacket) McCodec.decode(McCodec.encode(legacy))).groupRangeSupported());
        var upgraded = new WelcomePacket(Protocol.VERSION, 63102, "", false, false, false, true);
        assertEquals(upgraded, McCodec.decode(McCodec.encode(upgraded)));
    }
}
