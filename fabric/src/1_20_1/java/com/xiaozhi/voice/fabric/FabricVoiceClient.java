package com.xiaozhi.voice.fabric;

import com.xiaozhi.voice.VoiceMod;
import net.fabricmc.api.ClientModInitializer;

/** Fabric 1.20.1 客户端入口（语音功能尚未适配，见 {@link FabricVoice}）。 */
public class FabricVoiceClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        VoiceMod.log("客户端已加载（Fabric 1.20.1，语音功能未适配）");
    }
}
