package com.xiaozhi.voice.fabric;

import com.xiaozhi.voice.VoiceMod;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fabric 1.20.1 入口。
 *
 * <p><b>状态：语音功能尚未适配 1.20.1。</b>
 *
 * <p>原因：Fabric 在 MC 1.20.5 重写了整个网络 API。
 * 1.20.1 用 {@code PacketByteBuf} + {@code ServerPlayNetworking.registerGlobalReceiver(Identifier, ...)}，
 * 1.21.1 用 {@code CustomPayload} + {@code StreamCodec}，两套完全不兼容，
 * 无法共用同一份网络层代码。
 *
 * <p>服务端核心（UDP 语音、距离衰减、配置热重载）在 common 模块里已经可用且经过测试，
 * 缺的只是这层 MC 网络适配。要启用 1.20.1 只需在本目录补一份
 * {@code FabricNetworking}（旧 API）与 {@code FabricServer}，业务逻辑无需改动。
 */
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

        LOG.warn("xiaozhi-voice：1.20.1 的 MC 网络适配尚未完成，语音功能不可用。"
                + "核心逻辑已就绪，见 common-mc 模块。");
    }
}
