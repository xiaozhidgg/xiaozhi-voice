package com.xiaozhi.voice.protocol;

/**
 * 协议编解码异常。
 *
 * <p>用运行时异常而非受检异常：网络包解析失败属于"对端不可信"，
 * 调用方统一按包损坏处理并丢弃连接，不需要为每个读写都写 try-catch。
 */
public class ProtocolException extends RuntimeException {

    public ProtocolException(String message) {
        super(message);
    }

    public ProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
