package com.xiaozhi.voice.audio.spatial;

/**
 * 三维坐标（不可变）。
 *
 * <p>不依赖 Minecraft 的 {@code Vec3}，保持 audio 模块零 MC 依赖。
 */
public record Vec3(double x, double y, double z) {

    public static final Vec3 ORIGIN = new Vec3(0, 0, 0);

    public Vec3 add(Vec3 o) {
        return new Vec3(x + o.x, y + o.y, z + o.z);
    }

    public Vec3 subtract(Vec3 o) {
        return new Vec3(x - o.x, y - o.y, z - o.z);
    }

    public double distanceTo(Vec3 o) {
        double dx = x - o.x;
        double dy = y - o.y;
        double dz = z - o.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public double length() {
        return Math.sqrt(x * x + y * y + z * z);
    }
}
