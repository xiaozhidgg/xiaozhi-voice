package com.xiaozhi.voice.neoforge;

import com.xiaozhi.voice.mc.VoiceServerManager;
import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.ProtocolException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** NeoForge 客户端收发。 */
public final class NeoForgeClient {

    private static final Logger LOG = LoggerFactory.getLogger("xiaozhi-voice");

    private NeoForgeClient() {
    }

    /** 网络线程收到载荷后转给状态机。 */
    static void accept(byte[] data) {
        try {
            NeoForgeVoice.clientManager().accept(McCodec.decode(data));
        } catch (ProtocolException e) {
            LOG.debug("收到非法语音包: {}", e.getMessage());
        } catch (RuntimeException e) {
            LOG.warn("处理语音包失败", e);
        }
    }

    /** 客户端每 tick 驱动音频管线。 */
    public static void tick() {
        var manager = NeoForgeVoice.clientManager();
        if (manager != null && Minecraft.getInstance().player != null) {
            manager.tick();
        }
    }

    /** 玩家进服：初始化并握手。 */
    public static void onJoin() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        NeoForgeVoice.initClientManager(player.getUUID());
        var manager = NeoForgeVoice.clientManager();
        if (manager != null) {
            manager.initialize();
            manager.sendHello();
        }
    }

    /** 玩家退服：清理。 */
    public static void onLeave() {
        var manager = NeoForgeVoice.clientManager();
        if (manager != null) {
            manager.shutdown();
        }
        NeoForgeVoice.clearClientManager();
    }

    /** 玩家提示。 */
    public static void notify(String message, boolean actionBar) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) {
            p.displayClientMessage(Component.literal("[小智语音] " + message), actionBar);
        }
    }
}
