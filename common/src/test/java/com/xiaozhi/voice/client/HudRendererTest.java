package com.xiaozhi.voice.client;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HUD 文本生成测试。 */
class HudRendererTest {

    private static ClientManager.HudInfo info(boolean talking, boolean whisper,
                                              String group, int size, int speakers, String mode) {
        return new ClientManager.HudInfo(talking, whisper, group, size, speakers, mode);
    }

    @Test
    void nullInfoProducesNoLines() {
        assertTrue(HudRenderer.lines(null).isEmpty());
    }

    @Test
    void silentStateShowsPushToTalk() {
        List<String> lines = HudRenderer.lines(
                info(false, false, null, 0, 0, "PUSH_TO_TALK"));
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("按键说话"), lines.get(0));
        assertTrue(lines.get(0).startsWith("○"), "静音用空心圆");
    }

    @Test
    void talkingStateUsesFilledDot() {
        List<String> lines = HudRenderer.lines(
                info(true, false, null, 0, 0, "PUSH_TO_TALK"));
        assertTrue(lines.get(0).startsWith("●"), "说话用实心圆");
        assertTrue(lines.get(0).contains("说话中"));
    }

    @Test
    void voiceActivatedModeLabelDiffers() {
        List<String> lines = HudRenderer.lines(
                info(false, false, null, 0, 0, "VOICE_ACTIVITY"));
        assertTrue(lines.get(0).contains("语音激活"), lines.get(0));
    }

    @Test
    void whisperingAppended() {
        List<String> lines = HudRenderer.lines(
                info(true, true, null, 0, 0, "PUSH_TO_TALK"));
        assertTrue(lines.get(0).contains("耳语"));
    }

    @Test
    void groupLineShownWhenInGroup() {
        List<String> lines = HudRenderer.lines(
                info(false, false, "小队", 3, 0, "PUSH_TO_TALK"));
        assertEquals(2, lines.size());
        assertTrue(lines.get(1).contains("小队"));
        assertTrue(lines.get(1).contains("3 人"));
    }

    @Test
    void noGroupLineWhenNotInGroup() {
        List<String> lines = HudRenderer.lines(
                info(false, false, null, 0, 0, "PUSH_TO_TALK"));
        assertEquals(1, lines.size());
    }

    @Test
    void nearbySpeakersLineShown() {
        List<String> lines = HudRenderer.lines(
                info(false, false, null, 0, 2, "PUSH_TO_TALK"));
        assertEquals(2, lines.size());
        assertTrue(lines.get(1).contains("2 人"));
    }

    @Test
    void allThreeLinesWhenEverythingPresent() {
        List<String> lines = HudRenderer.lines(
                info(true, false, "小队", 4, 2, "PUSH_TO_TALK"));
        assertEquals(3, lines.size());
    }

    @Test
    void talkingUsesGreenColor() {
        var talking = info(true, false, null, 0, 0, "PUSH_TO_TALK");
        assertEquals(0xFF55FF55, HudRenderer.colorFor(talking, 0));

        var silent = info(false, false, null, 0, 0, "PUSH_TO_TALK");
        assertFalse(HudRenderer.colorFor(silent, 0) == 0xFF55FF55);
    }

    @Test
    void nullInfoColorIsWhite() {
        assertEquals(0xFFFFFFFF, HudRenderer.colorFor(null, 0));
    }
}
