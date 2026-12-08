package com.xiaozhi.voice.client;

import java.util.ArrayList;
import java.util.List;

/**
 * HUD 文本生成。
 *
 * <p>只产出字符串，不碰任何渲染 API——各平台拿到行列表自己画。
 * 这样六个目标（三加载器 × 两版本）不需要各写一套文案拼接逻辑，
 * 渲染代码也能压到十几行。
 */
public final class HudRenderer {

    private HudRenderer() {
    }

    /**
     * 生成要显示的行。
     *
     * @param info 状态快照
     * @return 行列表；空列表表示什么都不用画
     */
    public static List<String> lines(ClientManager.HudInfo info) {
        if (info == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>(3);

        // 第一行：自己的状态。用实心/空心圆点区分，比纯文字一眼可辨
        boolean voiceActivated = "VOICE_ACTIVITY".equalsIgnoreCase(info.activationMode());
        StringBuilder self = new StringBuilder();
        self.append(info.talking() ? "● " : "○ ");
        if (info.talking()) {
            self.append("说话中");
        } else {
            self.append(voiceActivated ? "语音激活" : "按键说话");
        }
        if (info.whispering()) {
            self.append("（耳语）");
        }
        out.add(self.toString());

        // 第二行：群组
        if (info.groupName() != null) {
            out.add("群组 " + info.groupName() + " · " + info.groupSize() + " 人");
        }

        // 第三行：附近有谁在说话
        if (info.nearbySpeakers() > 0) {
            out.add(info.nearbySpeakers() + " 人在附近说话");
        }

        return out;
    }

    /** 状态颜色：说话时绿色，静音时灰色。 */
    public static int colorFor(ClientManager.HudInfo info, int lineIndex) {
        if (info == null) {
            return 0xFFFFFFFF;
        }
        if (lineIndex == 0) {
            return info.talking() ? 0xFF55FF55 : 0xFFAAAAAA;
        }
        return 0xFFCCCCCC;
    }
}
