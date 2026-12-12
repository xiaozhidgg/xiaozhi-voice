package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.Protocol;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VoiceHandshakeTest {
    @Test
    void optionalClientsGetFullGraceOnEachEnable() {
        var handshake = new VoiceHandshake();
        for (int i = 0; i < 500; i++) assertFalse(handshake.tick(false));
        for (int i = 1; i < VoiceHandshake.GRACE_TICKS; i++) assertFalse(handshake.tick(true));
        assertFalse(handshake.tick(false));
        assertFalse(handshake.acceptHello(Protocol.VERSION - 1));
        for (int i = 1; i < VoiceHandshake.GRACE_TICKS; i++) assertFalse(handshake.tick(true));
        assertTrue(handshake.tick(true));
        assertFalse(handshake.tick(true));
    }

    @Test
    void compatibleHelloCountsEvenBeforeEnablingAndWithoutUdp() {
        var handshake = new VoiceHandshake();
        assertTrue(handshake.acceptHello(Protocol.VERSION));
        assertTrue(handshake.compatible());
        assertFalse(handshake.tick(false));
        for (int i = 0; i <= VoiceHandshake.GRACE_TICKS; i++) assertFalse(handshake.tick(true));
        var reconnect = new VoiceHandshake();
        assertFalse(reconnect.compatible());
        for (int i = 1; i < VoiceHandshake.GRACE_TICKS; i++) assertFalse(reconnect.tick(true));
        assertTrue(reconnect.acceptHello(Protocol.VERSION));
        assertFalse(reconnect.tick(true));
    }
}
