package com.xiaozhi.voice.fabric;

import com.xiaozhi.voice.VoiceMod;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Fabric 1.21.1 入口。 */
public class FabricVoice implements ModInitializer {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);

    @Override
    public void onInitialize() {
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

        FabricNetworking.register(FabricServer::managerFor);
        FabricServer.init();
        VoiceMod.log("已加载（Fabric 1.21.1）");
    }
}
