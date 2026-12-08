package com.xiaozhi.voice.protocol;

/**
 * 协议常量。
 *
 * <p>本模块不含任何 Minecraft 类，Fabric / NeoForge / Forge
 * 三平台共用同一份编解码实现，这是跨加载器互通的基础。
 */
public final class Protocol {

    /** 协议版本，握手时校验，不兼容则拒绝连接。 */
    public static final int VERSION = 1;

    /** 默认 UDP 语音端口。 */
    public static final int DEFAULT_VOICE_PORT = 24454;

    /** 默认最大语音距离（方块）。 */
    public static final double DEFAULT_MAX_DISTANCE = 48.0D;
    /** 默认耳语距离（方块）。 */
    public static final double DEFAULT_WHISPER_DISTANCE = 24.0D;

    /** 默认保活间隔（毫秒）。 */
    public static final int DEFAULT_KEEP_ALIVE = 1000;

    /** 音频包最大字节数（MTU）。 */
    public static final int DEFAULT_MTU = 1275;

    private Protocol() {
    }
}
