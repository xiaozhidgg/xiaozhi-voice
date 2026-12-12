package com.xiaozhi.voice.server;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ServerSessionTest {
    @Test
    void shortenedKeepAliveGivesOnlyExistingSessionsBoundedGrace() {
        var existing = session(10_000, 0);
        assertFalse(existing.timedOut(9_000, 200));
        assertFalse(existing.timedOut(18_999, 200));
        assertTrue(existing.timedOut(19_001, 200));
        var fresh = session(200, 9_000);
        assertFalse(fresh.timedOut(9_600, 200));
        assertTrue(fresh.timedOut(9_601, 200));
    }

    @Test
    void longerIntervalAppliesImmediately() {
        var session = session(200, 0);
        assertFalse(session.timedOut(1_000, 1_000));
        assertTrue(session.timedOut(3_001, 1_000));
    }

    @Test
    void expiringOldSessionPreservesPendingAndNewlyAuthenticatedSecrets() {
        var auth = new Authenticator();
        UUID id = UUID.randomUUID();
        byte[] old = auth.issueSecret(id);
        assertTrue(auth.verify(id, old));
        byte[] next = auth.issueSecret(id);
        auth.expireSession(id, old);
        assertFalse(auth.isAuthenticated(id));
        assertTrue(auth.verify(id, next));
        auth.expireSession(id, old);
        assertArrayEquals(next, auth.activeKey(id));
    }

    private static ServerSession session(int interval, long now) {
        return new ServerSession(UUID.randomUUID(), new InetSocketAddress(1234), new byte[16], interval, now);
    }
}
