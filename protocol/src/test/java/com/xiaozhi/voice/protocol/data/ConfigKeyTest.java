package com.xiaozhi.voice.protocol.data;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 配置项定义与校验测试。 */
class ConfigKeyTest {

    @Test
    void allKeysAreUnique() {
        long distinct = java.util.Arrays.stream(ConfigKey.values())
                .map(ConfigKey::key).distinct().count();
        assertEquals(ConfigKey.values().length, distinct);
    }

    @Test
    void byKeyFindsAll() {
        for (ConfigKey k : ConfigKey.values()) {
            assertEquals(k, ConfigKey.byKey(k.key()));
        }
    }

    @Test
    void byKeyReturnsNullForUnknown() {
        assertEquals(null, ConfigKey.byKey("no_such_key"));
    }

    @Test
    void defaultsPassOwnValidation() {
        // 默认值必须能通过自己的校验，否则首次启动就会报错
        for (ConfigKey k : ConfigKey.values()) {
            assertEquals(k.defaultValue(), k.validate(k.defaultValue()),
                    "默认值未通过校验: " + k.key());
        }
    }

    // ── 数值范围 ────────────────────────────────────────────

    @Test
    void intOutOfRangeRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ConfigKey.PORT.validate(80));      // 低于 1024
        assertThrows(IllegalArgumentException.class,
                () -> ConfigKey.PORT.validate(70000));   // 高于 65535
    }

    @Test
    void intInRangeAccepted() {
        assertEquals(25565, ConfigKey.PORT.validate(25565));
    }

    @Test
    void doubleOutOfRangeRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ConfigKey.MAX_VOICE_DISTANCE.validate(0.0));
        assertThrows(IllegalArgumentException.class,
                () -> ConfigKey.MAX_VOICE_DISTANCE.validate(1000.0));
    }

    @Test
    void mtuMatchesOpusPayloadLimitAndRejectsTruncation() {
        assertEquals(256, ConfigKey.MTU_SIZE.validate(256));
        assertEquals(1275, ConfigKey.MTU_SIZE.validate(1275));
        for (Number invalid : new Number[]{255, 1276, 1400, 256.5, 4294967552L}) {
            assertThrows(IllegalArgumentException.class, () -> ConfigKey.MTU_SIZE.validate(invalid));
        }
    }

    @Test
    void negativeBroadcastRangeAllowed() {
        // broadcast_range 的语义是"小于 0 表示跟随最大距离"，必须允许负数
        assertEquals(-1.0, ConfigKey.BROADCAST_RANGE.validate(-1.0));
    }

    // ── 类型收敛 ────────────────────────────────────────────

    @Test
    void intAndDoubleAreInterchangeable() {
        // TOML 里写 48 会被解析成 int，但配置项是 double，应自动收敛
        assertEquals(48.0, ConfigKey.MAX_VOICE_DISTANCE.validate(48));
    }

    @Test
    void wrongTypeRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ConfigKey.PORT.validate("not-a-number"));
        assertThrows(IllegalArgumentException.class,
                () -> ConfigKey.ENABLE_GROUPS.validate("true"));
    }

    @Test
    void nullRejected() {
        assertThrows(IllegalArgumentException.class, () -> ConfigKey.PORT.validate(null));
    }

    // ── 枚举 ────────────────────────────────────────────────

    @Test
    void enumAcceptsOnlyChoices() {
        assertEquals("VOIP", ConfigKey.CODEC.validate("VOIP"));
        assertEquals("AUDIO", ConfigKey.CODEC.validate("AUDIO"));
        assertThrows(IllegalArgumentException.class, () -> ConfigKey.CODEC.validate("MP3"));
    }

    // ── 元数据 ──────────────────────────────────────────────

    @Test
    void applyModesAreSensible() {
        // 端口改了必须重启（UDP socket 已绑定）
        assertEquals(ApplyMode.RESTART, ConfigKey.PORT.applyMode());
        // 距离改了应实时生效（服务端每帧读取）
        assertEquals(ApplyMode.LIVE, ConfigKey.MAX_VOICE_DISTANCE.applyMode());
        // MTU 改了要推送（客户端音频管线需要知道）
        assertEquals(ApplyMode.PUSH, ConfigKey.MTU_SIZE.applyMode());
    }

    @Test
    void numericKeysHaveSaneRanges() {
        for (ConfigKey k : ConfigKey.values()) {
            if (k.isNumeric()) {
                assertTrue(k.max() > k.min(),
                        k.key() + " 的 max 应大于 min：[" + k.min() + ", " + k.max() + "]");
            }
        }
    }

    @Test
    void enumKeysHaveChoices() {
        for (ConfigKey k : ConfigKey.values()) {
            if (k.kind() == ValueKind.ENUM) {
                assertTrue(!k.choices().isEmpty(), k.key() + " 是枚举但没定义可选值");
            }
        }
    }

    @Test
    void allKeysHaveDisplayNameAndDescription() {
        for (ConfigKey k : ConfigKey.values()) {
            assertTrue(k.displayName() != null && !k.displayName().isBlank(),
                    k.key() + " 缺少中文名");
            assertTrue(k.description() != null && !k.description().isBlank(),
                    k.key() + " 缺少说明");
        }
    }
}
