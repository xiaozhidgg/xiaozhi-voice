package com.xiaozhi.voice.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 协议编解码缓冲。
 *
 * <p>语义与 Minecraft 的 {@code FriendlyByteBuf} 保持一致（VarInt 长度前缀、
 * UTF-8 字符串），但完全不依赖 Minecraft，因此可在纯 Java 环境测试，
 * 也让三个加载器共用同一份编解码实现——这是跨加载器互通的基础。
 *
 * <p>写入自动扩容，读取越界抛 {@link ProtocolException}。
 */
public final class PacketBuffer {

    private static final int DEFAULT_CAPACITY = 256;
    /** 字符串长度上限，防止恶意包导致超大分配。 */
    private static final int MAX_STRING_BYTES = 32_767;
    /** 字节数组长度上限。 */
    private static final int MAX_ARRAY_BYTES = 1 << 21;  // 2 MiB

    private byte[] data;
    private int writePos;
    private int readPos;

    public PacketBuffer() {
        this(DEFAULT_CAPACITY);
    }

    public PacketBuffer(int capacity) {
        this.data = new byte[Math.max(16, capacity)];
    }

    /** 用已有数据构造读缓冲。 */
    public static PacketBuffer wrap(byte[] bytes) {
        PacketBuffer buf = new PacketBuffer(bytes.length);
        buf.data = bytes;
        buf.writePos = bytes.length;
        return buf;
    }

    // ── 写入 ────────────────────────────────────────────────

    private void ensure(int extra) {
        if (writePos + extra <= data.length) {
            return;
        }
        int newCap = Math.max(data.length * 2, writePos + extra);
        data = Arrays.copyOf(data, newCap);
    }

    public PacketBuffer writeByte(int value) {
        ensure(1);
        data[writePos++] = (byte) value;
        return this;
    }

    public PacketBuffer writeBoolean(boolean value) {
        return writeByte(value ? 1 : 0);
    }

    public PacketBuffer writeShort(int value) {
        ensure(2);
        data[writePos++] = (byte) (value >>> 8);
        data[writePos++] = (byte) value;
        return this;
    }

    public PacketBuffer writeInt(int value) {
        ensure(4);
        data[writePos++] = (byte) (value >>> 24);
        data[writePos++] = (byte) (value >>> 16);
        data[writePos++] = (byte) (value >>> 8);
        data[writePos++] = (byte) value;
        return this;
    }

    public PacketBuffer writeLong(long value) {
        ensure(8);
        for (int shift = 56; shift >= 0; shift -= 8) {
            data[writePos++] = (byte) (value >>> shift);
        }
        return this;
    }

    public PacketBuffer writeFloat(float value) {
        return writeInt(Float.floatToRawIntBits(value));
    }

    public PacketBuffer writeDouble(double value) {
        return writeLong(Double.doubleToRawLongBits(value));
    }

    /**
     * 写 VarInt（每字节 7 位有效，最高位为续位标志）。
     *
     * <p>与 Minecraft 的 VarInt 完全一致，便于后续接入 {@code FriendlyByteBuf}。
     */
    public PacketBuffer writeVarInt(int value) {
        while ((value & ~0x7F) != 0) {
            writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        return writeByte(value);
    }

    /** 写 UTF-8 字符串（VarInt 字节长度 + 内容）。null 按空串处理。 */
    public PacketBuffer writeString(String value) {
        String s = value == null ? "" : value;
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) {
            throw new ProtocolException("字符串过长: " + bytes.length + " > " + MAX_STRING_BYTES);
        }
        writeVarInt(bytes.length);
        ensure(bytes.length);
        System.arraycopy(bytes, 0, data, writePos, bytes.length);
        writePos += bytes.length;
        return this;
    }

    /** 写字节数组（VarInt 长度 + 内容）。 */
    public PacketBuffer writeByteArray(byte[] value) {
        if (value == null) {
            return writeVarInt(0);
        }
        if (value.length > MAX_ARRAY_BYTES) {
            throw new ProtocolException("数组过长: " + value.length);
        }
        writeVarInt(value.length);
        ensure(value.length);
        System.arraycopy(value, 0, data, writePos, value.length);
        writePos += value.length;
        return this;
    }

    /** 写 UUID（两个 long）。 */
    public PacketBuffer writeUuid(java.util.UUID uuid) {
        writeLong(uuid.getMostSignificantBits());
        writeLong(uuid.getLeastSignificantBits());
        return this;
    }

    // ── 读取 ────────────────────────────────────────────────

    private void require(int n) {
        if (readPos + n > writePos) {
            throw new ProtocolException(
                    "读取越界: 需要 " + n + " 字节，剩余 " + (writePos - readPos));
        }
    }

    public byte readByte() {
        require(1);
        return data[readPos++];
    }

    public int readUnsignedByte() {
        return readByte() & 0xFF;
    }

    public boolean readBoolean() {
        return readByte() != 0;
    }

    public short readShort() {
        require(2);
        short v = (short) (((data[readPos] & 0xFF) << 8) | (data[readPos + 1] & 0xFF));
        readPos += 2;
        return v;
    }

    public int readInt() {
        require(4);
        int v = ((data[readPos] & 0xFF) << 24)
                | ((data[readPos + 1] & 0xFF) << 16)
                | ((data[readPos + 2] & 0xFF) << 8)
                | (data[readPos + 3] & 0xFF);
        readPos += 4;
        return v;
    }

    public long readLong() {
        require(8);
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (data[readPos + i] & 0xFFL);
        }
        readPos += 8;
        return v;
    }

    public float readFloat() {
        return Float.intBitsToFloat(readInt());
    }

    public double readDouble() {
        return Double.longBitsToDouble(readLong());
    }

    public int readVarInt() {
        int result = 0;
        int shift = 0;
        while (true) {
            byte b = readByte();
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
            if (shift > 35) {
                throw new ProtocolException("VarInt 过长");
            }
        }
    }

    public String readString() {
        int len = readVarInt();
        if (len < 0 || len > MAX_STRING_BYTES) {
            throw new ProtocolException("字符串长度非法: " + len);
        }
        require(len);
        String s = new String(data, readPos, len, StandardCharsets.UTF_8);
        readPos += len;
        return s;
    }

    public byte[] readByteArray() {
        int len = readVarInt();
        if (len < 0 || len > MAX_ARRAY_BYTES) {
            throw new ProtocolException("数组长度非法: " + len);
        }
        require(len);
        byte[] out = Arrays.copyOfRange(data, readPos, readPos + len);
        readPos += len;
        return out;
    }

    public java.util.UUID readUuid() {
        return new java.util.UUID(readLong(), readLong());
    }

    // ── 状态 ────────────────────────────────────────────────

    /** 已写入的字节（仅有效部分）。 */
    public byte[] toByteArray() {
        return Arrays.copyOf(data, writePos);
    }

    public int readableBytes() {
        return writePos - readPos;
    }

    public int writeIndex() {
        return writePos;
    }

    /** 读取位置归零，用于重读。 */
    public PacketBuffer resetRead() {
        readPos = 0;
        return this;
    }
}
