package com.xiaozhi.voice.server;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * UDP 认证密钥管理。
 *
 * <p>流程：
 * <ol>
 *   <li>玩家进服，服务端通过 MC 加密通道下发 {@code SecretPacket}（一次性密钥）</li>
 *   <li>客户端用该密钥连 UDP，发送 {@code AuthPacket}</li>
 *   <li>服务端验证密钥，通过后**立即作废**这把密钥</li>
 * </ol>
 *
 * <p>密钥一次性是关键：即使被中间人截获，也只在极短窗口内可用，
 * 且重新申请需要走 MC 的加密 TCP 通道。
 *
 * <p>密钥 60 秒未使用自动作废——避免"申请了一直不用"的密钥长期有效。
 */
public class Authenticator {

    /** 密钥有效期（毫秒）。超时未使用即作废。 */
    private static final long SECRET_TTL_MS = 60_000L;

    private record PendingSecret(byte[] secret, long issuedAt) {
    }

    private final Map<UUID, PendingSecret> pending = new ConcurrentHashMap<>();
    /** 已认证玩家持有的密钥，用于后续音频包加解密。 */
    private final Map<UUID, byte[]> active = new ConcurrentHashMap<>();

    /**
     * 为玩家签发一次性密钥。
     *
     * <p>重复调用会覆盖旧密钥（旧的自然失效）。
     */
    public byte[] issueSecret(UUID playerId) {
        byte[] secret = Crypto.generateKey();
        pending.put(playerId, new PendingSecret(secret, System.currentTimeMillis()));
        return secret;
    }

    /**
     * 验证认证请求。
     *
     * <p>成功后：移除待定密钥、登记活跃密钥、返回 true。
     * 失败时不清除待定密钥（允许客户端重试一次，比如 UDP 包丢了）。
     */
    public boolean verify(UUID playerId, byte[] suppliedSecret) {
        PendingSecret ps = pending.get(playerId);
        if (ps == null) {
            return false;
        }
        if (System.currentTimeMillis() - ps.issuedAt() > SECRET_TTL_MS) {
            pending.remove(playerId);
            return false;
        }
        if (!Crypto.constantTimeEquals(ps.secret(), suppliedSecret)) {
            return false;
        }
        // 认证通过：密钥转为活跃，从待定池移除（一次性）
        pending.remove(playerId);
        active.put(playerId, ps.secret());
        return true;
    }

    /** 该玩家是否已通过认证。 */
    public boolean isAuthenticated(UUID playerId) {
        return active.containsKey(playerId);
    }

    /** 取玩家当前活跃密钥，未认证返回 null。 */
    public byte[] activeKey(UUID playerId) {
        return active.get(playerId);
    }

    /** 旧会话超时只释放本次密钥，不能撤销重连时刚签发或认证的密钥。 */
    void expireSession(UUID playerId, byte[] key) {
        active.remove(playerId, key);
    }

    /** 玩家离开时清理其全部密钥。 */
    public void revoke(UUID playerId) {
        pending.remove(playerId);
        active.remove(playerId);
    }

    /** 清理超时的待定密钥。由定时任务调用。 */
    public int sweepExpired() {
        long now = System.currentTimeMillis();
        int removed = 0;
        for (Map.Entry<UUID, PendingSecret> e : pending.entrySet()) {
            if (now - e.getValue().issuedAt() > SECRET_TTL_MS) {
                if (pending.remove(e.getKey(), e.getValue())) {
                    removed++;
                }
            }
        }
        return removed;
    }

    /** 已认证玩家数。 */
    public int authenticatedCount() {
        return active.size();
    }
}
