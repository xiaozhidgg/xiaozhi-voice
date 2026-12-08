package com.xiaozhi.voice.audio.spatial;

/**
 * 音量衰减模型。
 *
 * <p>纯计算，不依赖 OpenAL 设备，可在无音频设备的 CI 环境测试。
 *
 * <p>三种模型：
 * <ul>
 *   <li>{@link Linear}：线性衰减，距离 0 时为 1.0，达到最大距离时为 0。直观、可控</li>
 *   <li>{@link Inverse}：反比衰减，近距离变化剧烈、远距离平缓，更接近真实物理</li>
 *   <li>{@link Threshold}：阈值型，范围内保持全音量、超出立刻静音，没有渐变。
 *       适合"能听到就是能听到"的玩法，不存在"听不清"的中间态</li>
 *   <li>{@link None}：不衰减（群组聊天用，无视距离）</li>
 * </ul>
 */
public interface Attenuation {

    /**
     * 计算音量系数。
     *
     * @param distance 声源与听者的距离（方块）
     * @param maxRange 服务端给定的可听距离上限（方块）
     * @return 0.0 ~ 1.0 的音量系数
     */
    float gain(float distance, float maxRange);

    /** 线性衰减：最适合游戏内可控的语音距离。 */
    Attenuation LINEAR = (distance, maxRange) -> {
        if (maxRange <= 0F) {
            return 0F;
        }
        float d = Math.max(0F, distance);
        if (d >= maxRange) {
            return 0F;
        }
        return 1F - (d / maxRange);
    };

    /** 反比衰减：近处更清晰、远处更快变小。 */
    Attenuation INVERSE = (distance, maxRange) -> {
        if (maxRange <= 0F) {
            return 0F;
        }
        float d = Math.max(0F, distance);
        if (d >= maxRange) {
            return 0F;
        }
        // 加 1 避免 distance=0 时除零
        float raw = maxRange / (maxRange + d);
        // 保证到达 maxRange 时正好为 0，避免边缘处突然静音
        return raw * (1F - (d / maxRange));
    };

    /**
     * 阈值型：范围内全音量，超出直接静音。
     *
     * <p>与 LINEAR 的区别：LINEAR 在远处是"听不清但听得到"，
     * THRESHOLD 是"要么听得很清楚，要么完全听不到"。没有中间态，
     * 对玩家来说更可预测，也更适合 PVP 玩法（不存在"差一点就听不见"的运气成分）。
     */
    Attenuation THRESHOLD = (distance, maxRange) -> {
        if (maxRange <= 0F) {
            return 0F;
        }
        return Math.max(0F, distance) >= maxRange ? 0F : 1F;
    };

    /** 不衰减：群组聊天、无线电等场景。 */
    Attenuation NONE = (distance, maxRange) -> 1F;

    /** 按名称取模型，未知名称返回 LINEAR。 */
    static Attenuation byName(String name) {
        if (name == null) {
            return LINEAR;
        }
        return switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "inverse" -> INVERSE;
            case "threshold" -> THRESHOLD;
            case "none" -> NONE;
            default -> LINEAR;
        };
    }
}
