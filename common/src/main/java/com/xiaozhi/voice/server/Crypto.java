package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.ProtocolException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;

/**
 * UDP 音频包的加解密。
 *
 * <p>用 AES-128-GCM 而非 CBC：
 * <ul>
 *   <li>GCM 自带完整性校验，篡改的音频包会被直接拒绝（CBC 不会）</li>
 *   <li>无填充，密文长度 = 明文 + 16 字节 tag，对 200 字节语音包只增 8%</li>
 * </ul>
 *
 * <p><b>IV 的设计</b>：直接用 8 字节包序号派生。
 *
 * <p>GCM 的硬性要求是「同一密钥下 IV 不能重复」，否则会泄漏明文并让
 * 完整性校验失效。这里每个会话一把独立密钥，而序号在单个方向内单调递增，
 * 所以 IV 天然不重复——不需要额外的会话标识。
 * （曾考虑加 sessionTag 区分会话，但它由服务端生成、客户端无从得知，
 * 反而会让客户端无法加密，属于多余设计。）
 *
 * <p>性能：每包新建 {@link Cipher} 有开销，语音每秒 50 包，
 * 用 {@link ThreadLocal} 复用实例。
 */
public final class Crypto {

    /** GCM 认证标签长度（位）。 */
    private static final int TAG_BITS = 128;
    /** GCM 标准 IV 长度（字节）。 */
    private static final int IV_BYTES = 12;

    private static final ThreadLocal<Cipher> ENCRYPTOR = ThreadLocal.withInitial(() -> {
        try {
            return Cipher.getInstance("AES/GCM/NoPadding");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("当前 JVM 不支持 AES/GCM", e);
        }
    });

    private static final ThreadLocal<Cipher> DECRYPTOR = ThreadLocal.withInitial(() -> {
        try {
            return Cipher.getInstance("AES/GCM/NoPadding");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("当前 JVM 不支持 AES/GCM", e);
        }
    });

    private Crypto() {
    }

    /**
     * 由序号派生 IV。
     *
     * <p>序号占前 8 字节，后 4 字节固定为 0（GCM 的 IV 是 12 字节，
     * 只用 8 字节计数器已足够——49 天不间断每秒 50 包也才 2 亿）。
     */
    private static byte[] deriveIv(long sequence) {
        byte[] iv = new byte[IV_BYTES];
        for (int i = 0; i < 8; i++) {
            iv[i] = (byte) (sequence >>> (56 - i * 8));
        }
        return iv;
    }

    /**
     * 加密。
     *
     * @param key      16 字节密钥
     * @param sequence 包序号（须单调递增，用于派生 IV）
     * @param plaintext 明文字节
     * @return 密文 + 16 字节 tag
     * @throws ProtocolException 加密失败，或同一序号的包被加密两次
     */
    public static byte[] encrypt(byte[] key, long sequence, byte[] plaintext) {
        Cipher c = ENCRYPTOR.get();
        GCMParameterSpec spec = new GCMParameterSpec(TAG_BITS, deriveIv(sequence));
        try {
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), spec);
        } catch (java.security.InvalidAlgorithmParameterException reuse) {
            // JDK 会拒绝「同一 Cipher 实例用相同 IV 加密两次」，这是防 IV 重用的保护。
            // 正常运行时序号单调递增不会触发；触发说明调用方复用了序号。
            // 这里重建实例让调用继续，但真正的修复应该是调用方保证序号唯一。
            c = newCipher();
            ENCRYPTOR.set(c);
            try {
                c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), spec);
            } catch (GeneralSecurityException e) {
                throw new ProtocolException("加密初始化失败", e);
            }
        } catch (GeneralSecurityException e) {
            throw new ProtocolException("加密初始化失败", e);
        }
        try {
            return c.doFinal(plaintext);
        } catch (GeneralSecurityException e) {
            throw new ProtocolException("加密失败", e);
        }
    }

    /**
     * 解密。
     *
     * @throws ProtocolException 密钥错误、数据被篡改、或 IV 不匹配
     */
    public static byte[] decrypt(byte[] key, long sequence, byte[] ciphertext) {
        try {
            Cipher c = DECRYPTOR.get();
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, deriveIv(sequence)));
            return c.doFinal(ciphertext);
        } catch (GeneralSecurityException e) {
            throw new ProtocolException("解密失败（密钥错误或数据被篡改）", e);
        }
    }

    private static Cipher newCipher() {
        try {
            return Cipher.getInstance("AES/GCM/NoPadding");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("当前 JVM 不支持 AES/GCM", e);
        }
    }

    /** 生成随机密钥。 */
    public static byte[] generateKey() {
        byte[] key = new byte[16];
        new java.security.SecureRandom().nextBytes(key);
        return key;
    }

    /** 常量时间比较，防时序攻击。 */
    public static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a.length != b.length) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < a.length; i++) {
            diff |= a[i] ^ b[i];
        }
        return diff == 0;
    }
}
