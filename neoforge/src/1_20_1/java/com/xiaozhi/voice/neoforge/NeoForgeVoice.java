package com.xiaozhi.voice.neoforge;

import com.xiaozhi.voice.VoiceMod;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * NeoForge 1.20.1 主类。
 *
 * <p><b>状态：语音功能尚未接入 1.20.1。</b>
 *
 * <p>原因：NeoForge 1.20.1 是从 Forge 分叉的早期版本，网络 API 还是旧的
 * {@code SimpleChannel}（包名也是 {@code net.minecraftforge}，1.20.2 之后
 * 才改成 {@code net.neoforged} 并引入 {@code RegisterPayloadHandlersEvent}）。
 *
 * <p>服务端核心（UDP 语音、距离衰减、群组、配置热重载、命令）都在
 * {@code common} / {@code common-mc} 里，已完成并测试。缺的只是这层
 * 网络搬运代码，补齐后业务逻辑无需改动。
 */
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

        LOG.warn("xiaozhi-voice：1.20.1 的 MC 网络适配尚未完成，语音功能不可用。"
                + "核心逻辑已就绪，见 common-mc 模块。");
    }
}
