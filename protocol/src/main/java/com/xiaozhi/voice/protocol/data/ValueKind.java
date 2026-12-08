package com.xiaozhi.voice.protocol.data;

/**
 * 配置项的值类型。
 */
public enum ValueKind {
    BOOLEAN,
    INT,
    DOUBLE,
    STRING,
    /** 枚举型，取值限定在给定集合内（如 Opus 编码模式）。 */
    ENUM
}
