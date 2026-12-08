package com.xiaozhi.voice.server;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 认证密钥管理测试。 */
class AuthenticatorTest {

    @Test
    void issuedSecretIsVerifiable() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();

        byte[] secret = auth.issueSecret(player);
        assertNotNull(secret);
        assertEquals(16, secret.length);
        assertFalse(auth.isAuthenticated(player), "签发后还没认证");

        assertTrue(auth.verify(player, secret));
        assertTrue(auth.isAuthenticated(player));
    }

    @Test
    void secretIsOneTimeUse() {
        // 一次性是安全模型的核心：截获的密钥不能用第二次
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        byte[] secret = auth.issueSecret(player);

        assertTrue(auth.verify(player, secret));
        assertFalse(auth.verify(player, secret), "同一密钥不能用两次");
    }

    @Test
    void wrongSecretRejected() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        auth.issueSecret(player);

        assertFalse(auth.verify(player, new byte[16]));
    }

    @Test
    void wrongLengthSecretRejected() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        auth.issueSecret(player);

        assertFalse(auth.verify(player, new byte[8]));
        assertFalse(auth.verify(player, new byte[32]));
    }

    @Test
    void unissuedPlayerCannotAuthenticate() {
        Authenticator auth = new Authenticator();
        assertFalse(auth.verify(UUID.randomUUID(), new byte[16]));
    }

    @Test
    void failedAttemptDoesNotConsumeSecret() {
        // UDP 包可能丢失或乱序，允许客户端用正确密钥重试
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        byte[] secret = auth.issueSecret(player);

        assertFalse(auth.verify(player, new byte[16]));  // 错误密钥
        assertTrue(auth.verify(player, secret), "错误尝试后正确密钥仍应有效");
    }

    @Test
    void reissueInvalidatesOldSecret() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();

        byte[] first = auth.issueSecret(player);
        byte[] second = auth.issueSecret(player);

        assertFalse(auth.verify(player, first), "旧密钥应失效");
        assertTrue(auth.verify(player, second));
    }

    @Test
    void activeKeyAvailableAfterAuth() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        byte[] secret = auth.issueSecret(player);
        auth.verify(player, secret);

        assertArrayEquals(secret, auth.activeKey(player));
    }

    @Test
    void activeKeyNullBeforeAuth() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        auth.issueSecret(player);

        assertNull(auth.activeKey(player));
    }

    @Test
    void revokeClearsEverything() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        byte[] secret = auth.issueSecret(player);
        auth.verify(player, secret);

        auth.revoke(player);

        assertFalse(auth.isAuthenticated(player));
        assertNull(auth.activeKey(player));
        assertFalse(auth.verify(player, secret), "撤销后密钥不可再用");
    }

    @Test
    void revokeAlsoClearsPendingSecret() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        byte[] secret = auth.issueSecret(player);

        auth.revoke(player);

        assertFalse(auth.verify(player, secret), "撤销后待定密钥也应失效");
    }

    @Test
    void multiplePlayersAreIndependent() {
        Authenticator auth = new Authenticator();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();

        byte[] s1 = auth.issueSecret(p1);
        byte[] s2 = auth.issueSecret(p2);

        assertTrue(auth.verify(p1, s1));
        assertTrue(auth.verify(p2, s2));
        assertEquals(2, auth.authenticatedCount());

        // p1 的密钥不能用于 p2
        UUID p3 = UUID.randomUUID();
        byte[] s3 = auth.issueSecret(p3);
        assertFalse(auth.verify(p2, s3));
    }

    @Test
    void sweepDoesNotRemoveFreshSecrets() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        byte[] secret = auth.issueSecret(player);

        assertEquals(0, auth.sweepExpired());
        assertTrue(auth.verify(player, secret), "刚签发的密钥不该被清理");
    }

    @Test
    void authenticatedCountTracksCorrectly() {
        Authenticator auth = new Authenticator();
        assertEquals(0, auth.authenticatedCount());

        UUID p1 = UUID.randomUUID();
        auth.verify(p1, auth.issueSecret(p1));
        assertEquals(1, auth.authenticatedCount());

        UUID p2 = UUID.randomUUID();
        auth.verify(p2, auth.issueSecret(p2));
        assertEquals(2, auth.authenticatedCount());

        auth.revoke(p1);
        assertEquals(1, auth.authenticatedCount());
    }

    @Test
    void verifyWithNullSecretIsSafe() {
        Authenticator auth = new Authenticator();
        UUID player = UUID.randomUUID();
        auth.issueSecret(player);

        assertFalse(auth.verify(player, null));
    }
}
