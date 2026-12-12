package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.Protocol;

import java.net.SocketAddress;
import java.util.UUID;

/**
 * 一个已认证的 UDP 客户端会话。
 *
 * <p>持有远端地址与密钥。音频包加密需要按会话密钥和序号单独计算，
 * 因此每个听者都要独立加密一次——这也是为什么不能"加密一次群发"。
 */
public class ServerSession {

    private final UUID playerId;
    private volatile SocketAddress address;
    /** 会话密钥，认证后由 {@link Authenticator} 提供。 */
    private final byte[] key;

    private volatile long lastPacketTime;
    // 以下两个字段只由服务端 tick 更新。
    private int keepAlive;
    private long graceUntil;
    /** 发送序号，单调递增，用于派生加密 IV。 */
    private long sendSequence;

    /** 已处理的最大接收序号，用于拒绝重放的旧包。 */
    private int highestReceivedSequence = -1;

    public ServerSession(UUID playerId, SocketAddress address, byte[] key) {
        this(playerId, address, key, Protocol.DEFAULT_KEEP_ALIVE, System.currentTimeMillis());
    }

    ServerSession(UUID playerId, SocketAddress address, byte[] key, int keepAlive, long now) {
        this.keepAlive = keepAlive;
        this.playerId = playerId;
        this.address = address;
        this.key = key;
        this.lastPacketTime = now;
    }

    /** 缩短间隔时为在途配置留出至少一个旧周期；不重写最后收包时间，也不影响新会话。 */
    boolean timedOut(long now, int interval) {
        long timeout = 3L * interval;
        if (interval < keepAlive) {
            graceUntil = Math.max(graceUntil, now + Math.max(keepAlive, timeout));
        }
        keepAlive = interval;
        return now > graceUntil && now - lastPacketTime > timeout;
    }

    public UUID playerId() {
        return playerId;
    }

    public SocketAddress address() {
        return address;
    }

    public byte[] key() {
        return key;
    }

    /** 客户端换了端口（NAT 重绑定）时更新地址，不断开连接。 */
    public void updateAddress(SocketAddress newAddress) {
        this.address = newAddress;
    }

    public void touch() {
        this.lastPacketTime = System.currentTimeMillis();
    }

    public long millisSinceLastPacket() {
        return System.currentTimeMillis() - lastPacketTime;
    }

    /** 取下一個发送序号（加密 IV 用）。 */
    public synchronized long nextSendSequence() {
        return ++sendSequence;
    }

    /**
     * 检查并记录接收序号。
     *
     * @return 是否接受该包（重放的旧包返回 false）
     */
    public synchronized boolean acceptSequence(int sequence) {
        if (sequence <= highestReceivedSequence) {
            return false;
        }
        highestReceivedSequence = sequence;
        return true;
    }
}
