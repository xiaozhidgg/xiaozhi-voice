package com.xiaozhi.voice.neoforge;

import com.xiaozhi.voice.VoiceMod;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** NeoForge 入口。 */
@Mod(VoiceMod.MOD_ID)
public class NeoForgeVoice {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);

    public NeoForgeVoice() {
        VoiceMod.setLogger(new VoiceMod.Logger() {
            @Override
            public void info(String msg) {
                LOG.info(msg);
            }

            @Override
            public void warn(String msg) {
                LOG.warn(msg);
            }

            @Override
            public void warn(String msg, Throwable t) {
                LOG.warn(msg, t);
            }

            @Override
            public void error(String msg, Throwable t) {
                LOG.error(msg, t);
            }
        });

        NeoNetworking.register();
        NeoForgeServer.init();
        NeoForgeServer.initClientIfNeeded();

        VoiceMod.log("已加载（NeoForge）");
    }

    // ── 客户端管理器持有（用 Object 避免服务端加载客户端类）────────

    private static Object clientManagerHolder;

    public static com.xiaozhi.voice.client.ClientManager clientManager() {
        return clientManagerHolder instanceof com.xiaozhi.voice.client.ClientManager m ? m : null;
    }

    public static void initClientManager(java.util.UUID playerId) {
        clientManagerHolder = NeoNeoForgeClientBootstrap.createManager(playerId);
    }

    public static void clearClientManager() {
        clientManagerHolder = null;
    }
}
