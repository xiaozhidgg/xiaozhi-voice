package com.xiaozhi.voice.neoforge.v1201;

import com.xiaozhi.voice.VoiceMod;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * NeoForge 1.20.1 入口。
 *
 * <p>NeoForge 1.20.1 是从 Forge 分叉的，**包名仍是 {@code net.minecraftforge}**，
 * 到 1.20.2 才改成 {@code net.neoforged}。所以这个类与
 * {@link com.xiaozhi.voice.neoforge.NeoForgeVoice}（1.21.1 用）必须分开，
 * 由构建脚本按版本只编译其中一个。
 */
@Mod(VoiceMod.MOD_ID)
public class NeoForgeVoice1201 {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);

    public NeoForgeVoice1201() {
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

        VoiceMod.log("已加载（NeoForge 1.20.1）");
    }
}
