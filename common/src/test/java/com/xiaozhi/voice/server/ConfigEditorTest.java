package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.config.ConfigStore;
import com.xiaozhi.voice.protocol.data.ApplyMode;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 配置菜单构建测试。 */
class ConfigEditorTest {

    // ── 菜单结构 ────────────────────────────────────────────

    @Test
    void menuContainsAllKeys() {
        List<ConfigEditor.MenuItem> menu = ConfigEditor.buildMenu(new ConfigStore());
        assertEquals(ConfigKey.values().length, menu.size(), "每个配置项都应出现在菜单里");
    }

    @Test
    void menuIsSortedByApplyMode() {
        List<ConfigEditor.MenuItem> menu = ConfigEditor.buildMenu(new ConfigStore());

        // 实时生效的排最前（玩家最常改），需重启的排最后
        int firstRestart = -1;
        int lastLive = -1;
        for (int i = 0; i < menu.size(); i++) {
            ApplyMode m = menu.get(i).key().applyMode();
            if (m == ApplyMode.LIVE) {
                lastLive = i;
            }
            if (m == ApplyMode.RESTART && firstRestart < 0) {
                firstRestart = i;
            }
        }
        assertTrue(lastLive < firstRestart, "实时生效项应排在需重启项之前");
    }

    @Test
    void everyItemHasLabelAndHint() {
        for (ConfigEditor.MenuItem item : ConfigEditor.buildMenu(new ConfigStore())) {
            assertNotNull(item.label());
            assertFalse(item.label().isBlank(), item.key() + " 缺少标签");
            assertNotNull(item.hint());
            assertFalse(item.hint().isBlank(), item.key() + " 缺少提示");
        }
    }

    // ── 布尔项 ──────────────────────────────────────────────

    @Test
    void booleanHasToggleButton() {
        ConfigStore store = new ConfigStore();
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.ENABLE_GROUPS);

        assertEquals(1, item.buttons().size(), "布尔项应只有一个切换按钮");
        assertEquals("[已开启]", item.buttons().get(0).label());
        assertTrue(item.buttons().get(0).command().contains("enable_groups false"),
                "点击应切到相反值");
    }

    @Test
    void booleanFalseShowsOff() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.ENABLE_GROUPS, false);
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.ENABLE_GROUPS);

        assertEquals("[已关闭]", item.buttons().get(0).label());
        assertTrue(item.buttons().get(0).command().contains("enable_groups true"));
    }

    // ── 数值项 ──────────────────────────────────────────────

    @Test
    void numericHasUpAndDownButtons() {
        ConfigStore store = new ConfigStore();
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.MAX_VOICE_DISTANCE);

        assertEquals(2, item.buttons().size(), "中间值应同时有 +/-");
        assertEquals("[+]", item.buttons().get(0).label());
        assertEquals("[-]", item.buttons().get(1).label());
    }

    @Test
    void numericUpIncrementsByStep() {
        ConfigStore store = new ConfigStore();
        // 默认 48，步长 4
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.MAX_VOICE_DISTANCE);
        assertTrue(item.buttons().get(0).command().contains("52.0"),
                "应加 4，实际: " + item.buttons().get(0).command());
    }

    @Test
    void numericDownDecrementsByStep() {
        ConfigStore store = new ConfigStore();
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.MAX_VOICE_DISTANCE);
        assertTrue(item.buttons().get(1).command().contains("44.0"),
                "应减 4，实际: " + item.buttons().get(1).command());
    }

    @Test
    void atMaxOnlyDownButton() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.MAX_VOICE_DISTANCE, 512.0);  // 上限
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.MAX_VOICE_DISTANCE);

        assertEquals(1, item.buttons().size(), "到上限时不该有 + 按钮");
        assertEquals("[-]", item.buttons().get(0).label());
    }

    @Test
    void atMinOnlyUpButton() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.MAX_VOICE_DISTANCE, 1.0);  // 下限
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.MAX_VOICE_DISTANCE);

        assertEquals(1, item.buttons().size(), "到下限时不该有 - 按钮");
        assertEquals("[+]", item.buttons().get(0).label());
    }

    @Test
    void intClampedToMax() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.MTU_SIZE, 1390);  // 上限 1400，步长 25
        String up = ConfigEditor.stepped(ConfigKey.MTU_SIZE, 1390, +1);
        // 1390+25=1415 超过 1400，应钳制到 1400
        assertEquals("1400", up);
    }

    @Test
    void steppedReturnsNullAtBoundary() {
        // 已在边界，步进后值不变 → 返回 null 表示按钮不可用
        assertNull(ConfigEditor.stepped(ConfigKey.MAX_VOICE_DISTANCE, 512.0, +1));
        assertNull(ConfigEditor.stepped(ConfigKey.MAX_VOICE_DISTANCE, 1.0, -1));
    }

    // ── 枚举项 ──────────────────────────────────────────────

    @Test
    void enumCyclesThroughChoices() {
        assertEquals("AUDIO", ConfigEditor.nextChoice(ConfigKey.CODEC, "VOIP"));
        assertEquals("VOIP", ConfigEditor.nextChoice(ConfigKey.CODEC, "AUDIO"),
                "枚举应循环回到第一个");
    }

    @Test
    void enumUnknownValueFallsBackToFirst() {
        assertEquals("VOIP", ConfigEditor.nextChoice(ConfigKey.CODEC, "MP3"));
    }

    @Test
    void enumHasToggleButton() {
        ConfigStore store = new ConfigStore();
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.CODEC);

        assertEquals(1, item.buttons().size());
        assertEquals("[切换]", item.buttons().get(0).label());
        assertTrue(item.buttons().get(0).command().contains("AUDIO"));
    }

    // ── 字符串项 ────────────────────────────────────────────

    @Test
    void stringHasNoIncrementButtons() {
        ConfigStore store = new ConfigStore();
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.VOICE_HOST);

        // 默认空串，没有可清空的
        assertTrue(item.buttons().isEmpty(), "空字符串不该有按钮");
    }

    @Test
    void nonEmptyStringHasClearButton() {
        ConfigStore store = new ConfigStore();
        store.set(ConfigKey.VOICE_HOST, "voice.example.com");
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.VOICE_HOST);

        assertEquals(1, item.buttons().size());
        assertEquals("[清空]", item.buttons().get(0).label());
    }

    // ── 显示文本 ────────────────────────────────────────────

    @Test
    void booleanDisplayedAsChinese() {
        assertEquals("开", ConfigEditor.displayValue(ConfigKey.ENABLE_GROUPS, true));
        assertEquals("关", ConfigEditor.displayValue(ConfigKey.ENABLE_GROUPS, false));
    }

    @Test
    void emptyStringDisplayedClearly() {
        assertEquals("（空）", ConfigEditor.displayValue(ConfigKey.VOICE_HOST, ""));
    }

    @Test
    void nonEmptyStringIsQuoted() {
        assertEquals("\"host\"", ConfigEditor.displayValue(ConfigKey.VOICE_HOST, "host"));
    }

    @Test
    void doubleKeepsOneDecimal() {
        assertEquals("48.0", ConfigEditor.displayValue(ConfigKey.MAX_VOICE_DISTANCE, 48.0));
        assertEquals("32.5", ConfigEditor.displayValue(ConfigKey.MAX_VOICE_DISTANCE, 32.5));
    }

    // ── 命令格式 ────────────────────────────────────────────

    @Test
    void setCommandFormatIsCorrect() {
        assertEquals("xiaozhivoice set max_voice_distance 48.0",
                ConfigEditor.setCommand(ConfigKey.MAX_VOICE_DISTANCE, 48.0));
        assertEquals("xiaozhivoice set port 25565",
                ConfigEditor.setCommand(ConfigKey.PORT, 25565));
    }

    @Test
    void allButtonCommandsStartWithRoot() {
        ConfigStore store = new ConfigStore();
        for (ConfigEditor.MenuItem item : ConfigEditor.buildMenu(store)) {
            for (ConfigEditor.Button b : item.buttons()) {
                assertTrue(b.command().startsWith(ConfigEditor.COMMAND_ROOT + " "),
                        item.key() + " 的命令格式错误: " + b.command());
            }
        }
    }

    // ── 生效方式提示 ────────────────────────────────────────

    @Test
    void hintReflectsApplyMode() {
        assertTrue(ConfigEditor.hintOf(ConfigKey.MAX_VOICE_DISTANCE).contains("实时"));
        assertTrue(ConfigEditor.hintOf(ConfigKey.MTU_SIZE).contains("推送"));
        assertTrue(ConfigEditor.hintOf(ConfigKey.PORT).contains("重启"));
    }

    // ── 端到端：改完能读回 ──────────────────────────────────

    @Test
    void buttonValueCanBeAppliedBack() {
        // 模拟：点 [+] → 解析命令里的值 → set 回去 → 值真的变了
        ConfigStore store = new ConfigStore();
        ConfigEditor.MenuItem item = ConfigEditor.buildItem(store, ConfigKey.MAX_VOICE_DISTANCE);
        String cmd = item.buttons().get(0).command();

        String newValue = cmd.substring(cmd.lastIndexOf(' ') + 1);
        store.set(ConfigKey.MAX_VOICE_DISTANCE, Double.parseDouble(newValue));

        assertEquals(52.0, store.getDouble(ConfigKey.MAX_VOICE_DISTANCE));
    }
}
