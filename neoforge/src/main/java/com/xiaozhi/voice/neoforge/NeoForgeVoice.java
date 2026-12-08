package com.xiaozhi.voice.neoforge;

import com.xiaozhi.voice.VoiceMod;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * NeoForge 1.21.1 入口。
 *
 * <p>1.20.2+ 的 NeoForge 包名是 {@code net.neoforged}，
 * 1.20.1 仍是 {@code net.minecraftforge}（见
 * {@link com.xiaozhi.voice.neoforge.v1201.NeoForgeVoice1201}）。
 * 两个类由构建脚本按版本只编译其中一个。
 */
@Mod(VoiceMod.MOD_ID)
public class NeoForgeVoice {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);

    /** 1.21.1：接收 mod 事件总线。 */
    public NeoForgeVoice(net.neoforged.bus.api.IEventBus modEventBus) {
        init();
    }

    private void init() {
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

        VoiceMod.log("已加载（NeoForge 1.21.1）");
    }
}
