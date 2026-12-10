package com.xiaozhi.voice.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HUD 布局与拖拽测试。 */
class HudLayoutTest {

    // ── 布局 ────────────────────────────────────────────────

    @Test
    void widthIncludesFaceAndName() {
        int expected = HudLayout.FACE_SIZE + HudLayout.NAME_GAP + 3 * 6;
        assertEquals(expected, HudLayout.width("abc"));
    }

    @Test
    void widthWithNullName() {
        assertEquals(HudLayout.FACE_SIZE + HudLayout.NAME_GAP, HudLayout.width(null));
    }

    @Test
    void widthCapsLongNames() {
        int capped = HudLayout.FACE_SIZE + HudLayout.NAME_GAP
                + HudLayout.MAX_NAME_CHARS * 6;
        assertEquals(capped, HudLayout.width("a".repeat(50)));
    }

    @Test
    void heightIsRowsTimesRowHeight() {
        assertEquals(0, HudLayout.height(0));
        assertEquals(3 * HudLayout.ROW_HEIGHT, HudLayout.height(3));
    }

    @Test
    void negativeCountTreatedAsZero() {
        assertEquals(0, HudLayout.height(-2));
    }

    // ── 命中测试 ────────────────────────────────────────────

    @Test
    void hitInsideBlock() {
        assertTrue(HudLayout.hit(10, 10, 0, 0, 3, "abc"));
    }

    @Test
    void missOutsideBlock() {
        assertFalse(HudLayout.hit(100, 10, 0, 0, 3, "abc"));
        assertFalse(HudLayout.hit(10, 100, 0, 0, 3, "abc"));
    }

    @Test
    void missWhenNoSpeakers() {
        // 没有头像时不响应点击，否则整块空白区域都能拖动
        assertFalse(HudLayout.hit(10, 10, 0, 0, 0, "abc"));
    }

    @Test
    void boundaryIsExclusiveOnRightEdge() {
        int w = HudLayout.width("abc");
        assertTrue(HudLayout.hit(w - 1, 0, 0, 0, 1, "abc"));
        assertFalse(HudLayout.hit(w, 0, 0, 0, 1, "abc"));
    }

    // ── 钳制 ────────────────────────────────────────────────

    @Test
    void clampKeepsInsideScreen() {
        assertEquals(0, HudLayout.clampX(-50, 1920, "abc"));
        int maxX = 1920 - HudLayout.width("abc");
        assertEquals(maxX, HudLayout.clampX(5000, 1920, "abc"));
    }

    @Test
    void clampYKeepsAtLeastOneRowVisible() {
        // 拖到屏幕下方时至少留一行，否则就找不回来了
        int clamped = HudLayout.clampY(5000, 1080, 3);
        assertTrue(clamped <= 1080 - HudLayout.ROW_HEIGHT);
    }

    @Test
    void clampHandlesTinyScreen() {
        // 窗口极小也不能返回负数
        assertEquals(0, HudLayout.clampX(10, 5, "verylongname"));
        assertEquals(0, HudLayout.clampY(10, 5, 3));
    }

    // ── 截断 ────────────────────────────────────────────────

    @Test
    void shortNameKeptAsIs() {
        assertEquals("abc", HudLayout.truncate("abc"));
    }

    @Test
    void longNameTruncatedWithEllipsis() {
        String out = HudLayout.truncate("abcdefghijklmnopqrstuvwxyz");
        assertEquals(HudLayout.MAX_NAME_CHARS, out.length());
        assertTrue(out.endsWith("…"));
    }

    @Test
    void nullNameBecomesEmpty() {
        assertEquals("", HudLayout.truncate(null));
    }

    // ── 位置持久化与拖拽 ────────────────────────────────────

    @Test
    void defaultPositionIsTopLeft() {
        HudPosition pos = new HudPosition();
        assertEquals(4, pos.renderX(1920, "abc"));
        assertEquals(4, pos.renderY(1080, 2));
    }

    @Test
    void dragFollowsMouse(@TempDir Path dir) {
        HudPosition pos = new HudPosition();
        pos.load(dir);

        // 点在头像上开始拖
        assertTrue(pos.beginDrag(10, 10, 1920, 1080, 2, "abc"));
        assertTrue(pos.isDragging());

        // 往右下拖 100,50
        pos.updateDrag(110, 60, 1920, 1080, 2, "abc");
        pos.endDrag();

        assertEquals(104, pos.renderX(1920, "abc"));
        assertEquals(54, pos.renderY(1080, 2));
    }

    @Test
    void dragDoesNotStartOutsideBlock() {
        HudPosition pos = new HudPosition();
        assertFalse(pos.beginDrag(500, 500, 1920, 1080, 2, "abc"));
        assertFalse(pos.isDragging());
    }

    @Test
    void dragClampedToScreen(@TempDir Path dir) {
        HudPosition pos = new HudPosition();
        pos.load(dir);
        pos.beginDrag(10, 10, 1920, 1080, 2, "abc");
        // 拖到远超屏幕的位置
        pos.updateDrag(99999, 99999, 1920, 1080, 2, "abc");
        pos.endDrag();

        assertTrue(pos.rawX() <= 1920);
        assertTrue(pos.rawY() <= 1080);
    }

    @Test
    void positionSurvivesSaveAndLoad(@TempDir Path dir) {
        HudPosition a = new HudPosition();
        a.load(dir);
        a.beginDrag(10, 10, 1920, 1080, 2, "abc");
        a.updateDrag(310, 210, 1920, 1080, 2, "abc");
        a.endDrag();
        a.saveIfDirty(dir);

        HudPosition b = new HudPosition();
        b.load(dir);

        assertEquals(a.rawX(), b.rawX());
        assertEquals(a.rawY(), b.rawY());
    }

    @Test
    void missingFileUsesDefaults(@TempDir Path dir) {
        HudPosition pos = new HudPosition();
        pos.load(dir);   // 目录里没有配置文件
        assertEquals(4, pos.renderX(1920, "abc"));
    }

    @Test
    void corruptFileFallsBackToDefaults(@TempDir Path ignored) throws Exception {
        Path dir = ignored.resolve("corrupt");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.writeString(
                dir.resolve("xiaozhi-voice-client.properties"), "hud.x=notanumber\nhud.y=\n");

        HudPosition pos = new HudPosition();
        pos.load(dir);

        assertEquals(4, pos.renderX(1920, "abc"), "坏值应回退到默认");
    }

    @Test
    void showNamesTogglesAndPersists(@TempDir Path dir) {
        HudPosition pos = new HudPosition();
        pos.load(dir);
        assertTrue(pos.showNames());

        pos.nextIdentityDisplay();
        assertFalse(pos.showNames());
        pos.saveIfDirty(dir);

        HudPosition again = new HudPosition();
        again.load(dir);
        assertFalse(again.showNames());
    }

    @Test
    void hudIdentityMigratesOldSettingsAndPersistsPins(@TempDir Path dir) throws Exception {
        java.nio.file.Files.writeString(dir.resolve("xiaozhi-voice-client.properties"), "hud.showNames=false\n");
        var pos = new HudPosition();
        pos.load(dir);
        assertEquals(HudPosition.IdentityDisplay.FACE_ONLY,pos.identityDisplay());
        assertFalse(pos.showNames());
        assertTrue(pos.showFaces());
        pos.nextIdentityDisplay();
        pos.togglePinGroupMembers();
        pos.saveIfDirty(dir);
        var saved = new HudPosition();
        saved.load(dir);
        assertEquals(HudPosition.IdentityDisplay.NAME_ONLY,saved.identityDisplay());
        assertFalse(saved.showFaces());
        assertTrue(saved.showNames());
        assertTrue(saved.pinGroupMembers());
    }

    @Test
    void targetModeAndScalePersistAndHudStaysWithinScaledBounds(@TempDir Path dir) {
        var pos = new HudPosition();
        pos.nextTargetDisplay(); pos.nextTargetDisplay(); pos.nextTargetDisplay();
        pos.setScalePercent(175);
        pos.set(90, 115);
        pos.saveIfDirty(dir);
        var reloaded = new HudPosition();
        reloaded.load(dir);
        assertEquals(HudPosition.TargetDisplay.OFF,reloaded.targetDisplay());
        assertEquals(175,reloaded.scalePercent());
        assertEquals(90,reloaded.rawX());
        assertEquals(115,reloaded.rawY());
        assertEquals(50,HudPosition.clampToScreen(90,120,70));
        assertEquals(0,HudPosition.clampToScreen(90,40,70));
    }

    @Test
    void subtitleAnchorPersistsSeparatelyAndScalesWithWindow(@TempDir Path dir) {
        var pos=new HudPosition();
        assertEquals(320,pos.captionCenter(640));
        assertEquals(302,pos.captionBottom(360));
        pos.set(24,30);
        pos.setCaptionAnchor(160,270,640,360);
        pos.saveIfDirty(dir);
        var restored=new HudPosition();restored.load(dir);
        assertEquals(320,restored.captionCenter(1280));
        assertEquals(540,restored.captionBottom(720));
        restored.resetCaptionAnchor();restored.saveIfDirty(dir);
        var reset=new HudPosition();reset.load(dir);
        assertEquals(24,reset.rawX());
        assertEquals(30,reset.rawY());
        assertEquals(640,reset.captionCenter(1280));
        assertEquals(662,reset.captionBottom(720));
    }

    @Test
    void saveWithoutChangeDoesNotWrite(@TempDir Path dir) {
        HudPosition pos = new HudPosition();
        pos.load(dir);
        pos.saveIfDirty(dir);   // 没有改动
        assertFalse(java.nio.file.Files.exists(
                dir.resolve("xiaozhi-voice-client.properties")));
    }
}
