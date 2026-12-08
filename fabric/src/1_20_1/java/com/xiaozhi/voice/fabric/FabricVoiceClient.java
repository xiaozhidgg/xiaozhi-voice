package com.xiaozhi.voice.fabric;

import com.xiaozhi.voice.VoiceMod;
import net.fabricmc.api.ClientModInitializer;

/** Fabric 1.20.1 客户端入口。 */
public class FabricVoiceClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        FabricClient.registerKeys();
        FabricClient.init();
        VoiceMod.log("客户端已加载（Fabric 1.20.1）");
    }
}
