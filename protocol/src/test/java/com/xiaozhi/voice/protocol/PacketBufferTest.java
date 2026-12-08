package com.xiaozhi.voice.protocol;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PacketBuffer 读写往返测试。 */
class PacketBufferTest {

    @Test
    void primitiveRoundTrip() {
        PacketBuffer w = new PacketBuffer();
        w.writeByte(0x7F);
        w.writeBoolean(true);
        w.writeBoolean(false);
        w.writeShort(0x1234);
        w.writeInt(0x12345678);
        w.writeLong(0x123456789ABCDEF0L);
        w.writeFloat(3.14F);
        w.writeDouble(2.718281828);

        PacketBuffer r = PacketBuffer.wrap(w.toByteArray());
        assertEquals(0x7F, r.readByte());
        assertTrue(r.readBoolean());
        assertEquals(false, r.readBoolean());
        assertEquals((short) 0x1234, r.readShort());
        assertEquals(0x12345678, r.readInt());
        assertEquals(0x123456789ABCDEF0L, r.readLong());
        assertEquals(3.14F, r.readFloat(), 1e-6);
        assertEquals(2.718281828, r.readDouble(), 1e-12);
    }

    @Test
    void negativeValuesRoundTrip() {
        PacketBuffer w = new PacketBuffer();
        w.writeInt(-1);
        w.writeInt(Integer.MIN_VALUE);
        w.writeLong(Long.MIN_VALUE);
        w.writeShort(-1);
        w.writeDouble(-0.5D);

        PacketBuffer r = PacketBuffer.wrap(w.toByteArray());
        assertEquals(-1, r.readInt());
        assertEquals(Integer.MIN_VALUE, r.readInt());
        assertEquals(Long.MIN_VALUE, r.readLong());
        assertEquals((short) -1, r.readShort());
        assertEquals(-0.5D, r.readDouble());
    }

    @Test
    void varIntRoundTrip() {
        int[] values = {0, 1, 127, 128, 255, 16383, 16384, 2097151,
                Integer.MAX_VALUE, -1, Integer.MIN_VALUE};
        PacketBuffer w = new PacketBuffer();
        for (int v : values) {
            w.writeVarInt(v);
        }
        PacketBuffer r = PacketBuffer.wrap(w.toByteArray());
        for (int v : values) {
            assertEquals(v, r.readVarInt(), "VarInt 往返失败: " + v);
        }
    }

    @Test
    void varIntIsCompactForSmallValues() {
        // 小值应只占 1 字节，这是 VarInt 的意义所在
        PacketBuffer w = new PacketBuffer();
        w.writeVarInt(0);
        assertEquals(1, w.writeIndex());

        PacketBuffer w2 = new PacketBuffer();
        w2.writeVarInt(127);
        assertEquals(1, w2.writeIndex());
    }

    @Test
    void stringRoundTrip() {
        String[] values = {"", "hello", "中文测试", "🇨🇳 emoji", "a".repeat(1000)};
        PacketBuffer w = new PacketBuffer();
        for (String s : values) {
            w.writeString(s);
        }
        PacketBuffer r = PacketBuffer.wrap(w.toByteArray());
        for (String s : values) {
            assertEquals(s, r.readString());
        }
    }

    @Test
    void nullStringBecomesEmpty() {
        PacketBuffer w = new PacketBuffer();
        w.writeString(null);
        assertEquals("", PacketBuffer.wrap(w.toByteArray()).readString());
    }

    @Test
    void byteArrayRoundTrip() {
        byte[] data = {1, 2, 3, -1, -128, 127};
        PacketBuffer w = new PacketBuffer();
        w.writeByteArray(data);
        assertArrayEquals(data, PacketBuffer.wrap(w.toByteArray()).readByteArray());
    }

    @Test
    void emptyByteArrayRoundTrip() {
        PacketBuffer w = new PacketBuffer();
        w.writeByteArray(new byte[0]);
        assertEquals(0, PacketBuffer.wrap(w.toByteArray()).readByteArray().length);
    }

    @Test
    void uuidRoundTrip() {
        java.util.UUID uuid = java.util.UUID.randomUUID();
        PacketBuffer w = new PacketBuffer();
        w.writeUuid(uuid);
        assertEquals(uuid, PacketBuffer.wrap(w.toByteArray()).readUuid());
    }

    @Test
    void autoGrows() {
        PacketBuffer w = new PacketBuffer(4);
        for (int i = 0; i < 1000; i++) {
            w.writeInt(i);
        }
        assertEquals(4000, w.writeIndex());
        PacketBuffer r = PacketBuffer.wrap(w.toByteArray());
        for (int i = 0; i < 1000; i++) {
            assertEquals(i, r.readInt());
        }
    }

    @Test
    void readBeyondEndThrows() {
        PacketBuffer r = PacketBuffer.wrap(new byte[]{1, 2});
        r.readByte();
        r.readByte();
        assertThrows(ProtocolException.class, r::readByte);
    }

    @Test
    void maliciousStringLengthThrows() {
        // 手工构造一个声明超长字符串的包，应被拒绝而不是尝试分配
        PacketBuffer w = new PacketBuffer();
        w.writeVarInt(Integer.MAX_VALUE);
        PacketBuffer r = PacketBuffer.wrap(w.toByteArray());
        assertThrows(ProtocolException.class, r::readString);
    }

    @Test
    void readableBytesIsAccurate() {
        PacketBuffer w = new PacketBuffer();
        w.writeInt(1);
        w.writeInt(2);
        PacketBuffer r = PacketBuffer.wrap(w.toByteArray());
        assertEquals(8, r.readableBytes());
        r.readInt();
        assertEquals(4, r.readableBytes());
    }
}
