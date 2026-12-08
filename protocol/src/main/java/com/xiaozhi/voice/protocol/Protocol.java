package com.xiaozhi.voice.protocol;

/**
 * 协议常量。
 *
 * <p>本模块不含任何 Minecraft 类，Fabric / NeoForge / Forge
 * 三平台共用同一份编解码实现，这是跨加载器互通的基础。
 */
public final class Protocol {

    /** 协议版本，握手时校验，不兼容则拒绝连接。 */
    /**
     * 协议版本。
     *
     * <p>2：ConfigSnapshot 增加 attenuationModel / activationMode 两个字段。
     * 包结构变了，老客户端会被 WelcomePacket 的版本校验拒绝——
     * 这是有意的：宁可明确要求升级，也不要让客户端按旧结构解析出错位的数据。
     */
    public static final int VERSION = 2;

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
