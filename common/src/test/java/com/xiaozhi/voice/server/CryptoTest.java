package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.ProtocolException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 音频包加解密测试。 */
class CryptoTest {

    private static final byte[] KEY = new byte[16];

    static {
        for (int i = 0; i < 16; i++) {
            KEY[i] = (byte) (i * 7);
        }
    }

    @Test
    void encryptDecryptRoundTrip() {
        byte[] plain = "语音数据测试".getBytes(StandardCharsets.UTF_8);
        byte[] cipher = Crypto.encrypt(KEY, 1, plain);
        byte[] back = Crypto.decrypt(KEY, 1, cipher);

        assertArrayEquals(plain, back);
    }

    @Test
    void ciphertextDiffersFromPlaintext() {
        byte[] plain = new byte[200];
        java.util.Arrays.fill(plain, (byte) 0x41);
        byte[] cipher = Crypto.encrypt(KEY, 1, plain);

        // GCM 密文长度 = 明文 + 16 字节 tag
        assertEquals(plain.length + 16, cipher.length);
        assertFalse(java.util.Arrays.equals(plain, java.util.Arrays.copyOf(cipher, plain.length)));
    }

    @Test
    void sameInputDifferentSequenceGivesDifferentCipher() {
        // IV 由序号派生，序号不同则密文必须不同
        byte[] plain = "same".getBytes(StandardCharsets.UTF_8);
        byte[] c1 = Crypto.encrypt(KEY, 1, plain);
        byte[] c2 = Crypto.encrypt(KEY, 2, plain);

        assertNotEquals(java.util.Arrays.toString(c1), java.util.Arrays.toString(c2));
    }

    @Test
    void reusedSequenceStillEncrypts() {
        // 同一序号重复加密在 JDK 里会被拒绝（防 IV 重用），
        // Crypto 内部会重建 Cipher 兜底。这里验证兜底生效且结果可解密。
        byte[] plain = "same".getBytes(StandardCharsets.UTF_8);
        byte[] c1 = Crypto.encrypt(KEY, 5, plain);
        byte[] c2 = Crypto.encrypt(KEY, 5, plain);

        assertArrayEquals(plain, Crypto.decrypt(KEY, 5, c1));
        assertArrayEquals(plain, Crypto.decrypt(KEY, 5, c2));
    }

    @Test
    void wrongKeyFailsToDecrypt() {
        byte[] plain = "secret".getBytes(StandardCharsets.UTF_8);
        byte[] cipher = Crypto.encrypt(KEY, 1, plain);

        byte[] wrongKey = KEY.clone();
        wrongKey[0] ^= (byte) 0xFF;

        assertThrows(ProtocolException.class, () -> Crypto.decrypt(wrongKey, 1, cipher));
    }

    @Test
    void wrongSequenceFailsToDecrypt() {
        byte[] cipher = Crypto.encrypt(KEY, 10, "x".getBytes(StandardCharsets.UTF_8));
        assertThrows(ProtocolException.class, () -> Crypto.decrypt(KEY, 11, cipher));
    }

    @Test
    void tamperedCiphertextIsRejected() {
        // 这是选 GCM 而非 CBC 的核心原因：能检测篡改
        byte[] cipher = Crypto.encrypt(KEY, 1, "important".getBytes(StandardCharsets.UTF_8));
        cipher[0] ^= 0x01;

        assertThrows(ProtocolException.class, () -> Crypto.decrypt(KEY, 1, cipher),
                "篡改的包必须被拒绝，否则攻击者能往音频流里注入噪声");
    }

    @Test
    void truncatedCiphertextIsRejected() {
        byte[] cipher = Crypto.encrypt(KEY, 1, "important".getBytes(StandardCharsets.UTF_8));
        byte[] truncated = java.util.Arrays.copyOf(cipher, cipher.length - 1);

        assertThrows(ProtocolException.class, () -> Crypto.decrypt(KEY, 1, truncated));
    }

    @Test
    void emptyPlaintextWorks() {
        byte[] cipher = Crypto.encrypt(KEY, 1, new byte[0]);
        assertEquals(16, cipher.length, "空明文加密后只剩 tag");
        assertEquals(0, Crypto.decrypt(KEY, 1, cipher).length);
    }

    @Test
    void generateKeyIsRandomAndCorrectLength() {
        byte[] k1 = Crypto.generateKey();
        byte[] k2 = Crypto.generateKey();

        assertEquals(16, k1.length);
        assertEquals(16, k2.length);
        assertFalse(java.util.Arrays.equals(k1, k2), "两次生成的密钥不应相同");
    }

    @Test
    void constantTimeEqualsWorks() {
        byte[] a = {1, 2, 3};
        assertTrue(Crypto.constantTimeEquals(a, new byte[]{1, 2, 3}));
        assertFalse(Crypto.constantTimeEquals(a, new byte[]{1, 2, 4}));
        assertFalse(Crypto.constantTimeEquals(a, new byte[]{1, 2}));
        assertFalse(Crypto.constantTimeEquals(a, new byte[]{1, 2, 3, 4}));
    }

    @Test
    void constantTimeEqualsHandlesNull() {
        assertTrue(Crypto.constantTimeEquals(null, null));
        assertFalse(Crypto.constantTimeEquals(null, new byte[]{1}));
        assertFalse(Crypto.constantTimeEquals(new byte[]{1}, null));
    }

    @Test
    void largePayloadRoundTrip() {
        // 一次编码的多帧音频可能接近 MTU 上限
        byte[] plain = new byte[1400];
        for (int i = 0; i < plain.length; i++) {
            plain[i] = (byte) (i % 251);
        }
        byte[] cipher = Crypto.encrypt(KEY, 99, plain);
        assertArrayEquals(plain, Crypto.decrypt(KEY, 99, cipher));
    }
}
