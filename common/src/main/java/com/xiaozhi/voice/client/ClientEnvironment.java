package com.xiaozhi.voice.client;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.server.PlayerView;

import java.util.UUID;

/**
 * 客户端运行环境。
 *
 * <p>由各加载器实现（Fabric/NeoForge/Forge 的 API 各不相同）。
 * 客户端逻辑通过这个接口与 Minecraft 交互，因此本模块不依赖 MC，可以单测。
 */
public interface ClientEnvironment {

    /** 本地玩家，未进入世界时返回 null。 */
    PlayerView localPlayer();

    /** 按 UUID 查其他玩家，不在视野/未加载时返回 null。 */
    PlayerView playerById(UUID uuid);

    /** 发送 MC 通道包到服务端。 */
    void sendToServer(McPacket packet);

    /**
     * MC 服务器地址。
     *
     * <p>服务端配置的 {@code voice_host} 为空时，用它作为语音服务器地址
     * （语音与 MC 通常在同一台机器）。
     */
    java.net.InetSocketAddress mcServerAddress();

    /**
     * UDP 接收线程调用：异步投递到客户端主线程，切勿在接收线程直接执行。
     * 未实现调度的环境仍由 {@link ClientManager#tick()} 消费音频。
     */
    default void scheduleVoiceTask(Runnable task) {}

    /** 按键说话是否按下。 */
    boolean isPushToTalkDown();

    /** 耳语键是否按下。 */
    boolean isWhisperDown();

    /**
     * 客户端配置目录（存 HUD 位置等本地设置）。
     *
     * <p>这些是每个玩家自己的偏好，不能放服务端——
     * 服务端不该知道你的 HUD 拖到哪了。
     */
    java.nio.file.Path configDir();

    /** 相机位置（用于 3D 音频的监听者）。通常比玩家脚部位置高 1.6 格。 */
    Vec3 cameraPosition();

    /** 相机朝向（已归一化）。 */
    Vec3 cameraForward();

    /** 相机上方向（通常 (0,1,0)）。 */
    Vec3 cameraUp();

    /** 输出提示消息给玩家（聊天栏或动作栏）。 */
    void notifyPlayer(String message);

    /** 输出错误消息。 */
    void notifyError(String message);
}
