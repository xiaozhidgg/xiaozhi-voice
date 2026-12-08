package com.xiaozhi.voice.forge;

import com.xiaozhi.voice.VoiceMod;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Forge 1.21.1 主类。
 *
 * <p><b>状态：语音功能尚未接入 Forge 1.21.1。</b>
 *
 * <p>原因：Forge 在 1.21 移除了 {@code net.minecraftforge.network.SimpleChannel}
 * 整套 API（1.20.1 用的那套），改为自己的 {@code ChannelBuilder} 体系。
 * 新 API 的确切包名与用法需要对照 Forge 1.21.1 的文档确认，
 * 不能从 NeoForge 的 API 推断（两者虽然同源，但网络层有差异）。
 *
 * <p>业务逻辑（UDP 语音、距离衰减、群组、配置热重载、命令）都在
 * {@code common} / {@code common-mc} 里，已完成并测试。
 * 补齐这层网络搬运即可启用，无需改动业务代码。
 */
@Mod(VoiceMod.MOD_ID)
public class ForgeVoice {

    private static final Logger LOG = LoggerFactory.getLogger(VoiceMod.MOD_ID);

    public ForgeVoice() {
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

        LOG.warn("xiaozhi-voice：Forge 1.21.1 的网络适配尚未完成，语音功能不可用。"
                + "核心逻辑已就绪，见 common-mc 模块。");
    }
}
