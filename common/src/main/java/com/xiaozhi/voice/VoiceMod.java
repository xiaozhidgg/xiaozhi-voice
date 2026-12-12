package com.xiaozhi.voice;

/** 公共常量与日志。 */
public final class VoiceMod {

    public static final String MOD_ID = "xiaozhi-voice";
    public static final String MOD_NAME = "Xiaozhi Voice";
    /** 命令根节点。 */
    public static final String COMMAND = "xiaozhivoice";
    /** 权限等级 2 = OP。 */
    public static final int PERMISSION_LEVEL = 2;

    /** 协议版本，握手时校验。 */
    public static final int PROTOCOL_VERSION = com.xiaozhi.voice.protocol.Protocol.VERSION;

    private VoiceMod() {
    }

    /** 各平台提供的日志记录器。 */
    public interface Logger {
        void info(String msg);

        void warn(String msg);

        void warn(String msg, Throwable t);

        void error(String msg, Throwable t);
    }

    private static Logger logger;

    public static void setLogger(Logger l) {
        logger = l;
    }

    public static Logger logger() {
        return logger;
    }

    public static void log(String msg) {
        if (logger != null) {
            logger.info("[" + MOD_NAME + "] " + msg);
        }
    }
}
