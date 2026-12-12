package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.Protocol;

/** 一次 MC 登录的握手状态。只要求兼容的 Hello，不以 UDP、麦克风或可选能力判断安装情况。 */
public final class VoiceHandshake {
    // 以服务器 tick 计时，卡顿或暂停不会消耗玩家的握手机会。
    static final int GRACE_TICKS = 15 * 20;
    private boolean compatible;
    private int waitingTicks;

    public boolean acceptHello(int protocolVersion) {
        if (protocolVersion != Protocol.VERSION) return false;
        compatible = true;
        return true;
    }

    public boolean compatible() {
        return compatible;
    }

    /** 开启强制模式后才计时；关闭再开启重新给足宽限。每个连接只触发一次。 */
    public boolean tick(boolean required) {
        if (!required || compatible) {
            waitingTicks = 0;
            return false;
        }
        return waitingTicks < GRACE_TICKS && ++waitingTicks == GRACE_TICKS;
    }
}
