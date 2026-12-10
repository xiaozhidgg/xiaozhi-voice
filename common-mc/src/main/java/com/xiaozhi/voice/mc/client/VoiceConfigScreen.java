package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.protocol.data.ApplyMode;
import com.xiaozhi.voice.protocol.data.ConfigKey;
import com.xiaozhi.voice.protocol.data.ValueKind;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket.Action;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
import java.util.Map;

/** 服务端语音配置页：由 OP 或单人世界房主使用，不触发聊天指令。 */
final class VoiceConfigScreen extends Screen {
    private static final ConfigKey[] KEYS = ConfigKey.values();
    private static final int ROW_HEIGHT = 22;
    private static final int MAX_PANEL_HEIGHT = 256;
    private static final long TIMEOUT = 5_000_000_000L;

    private final Screen parent;
    private final ClientManager voice;
    private Map<String, String> values = Map.of();
    private ConfigKey selected;
    private String draft = "";
    private Component status;
    private int statusColor;
    private int pendingId;
    private Action pendingAction;
    private long sentAt;
    private boolean opened;
    private int top, bottom, left, panelWidth, footer, page, totalPages;

    VoiceConfigScreen(Screen parent, ClientManager voice) {
        super(text("title"));
        this.parent = parent;
        this.voice = voice;
    }

    @Override
    protected void init() {
        if (!opened) {
            opened = true;
            request(Action.READ, "", "");
        } else {
            rebuild();
        }
    }

    static boolean canEdit(Minecraft client) {
        var player = client.player;
        if (player == null) return false;
        if (player.hasPermissions(2)) return true;
        var server = client.getSingleplayerServer();
        var connection = client.getConnection();
        return server != null && connection != null && connection.getConnection().isMemoryConnection()
                && server.isSingleplayerOwner(player.getGameProfile());
    }

    @Override
    public void tick() {
        if (!canEdit(minecraft)) {
            minecraft.setScreen(null);
            return;
        }
        if (pendingId == 0) return;
        var response = voice.latestAdminConfig();
        if (response != null && response.requestId() == pendingId) {
            pendingId = 0;
            if (response.error().isEmpty()) {
                values = response.values();
                if (selected != null) draft = values.getOrDefault(selected.key(), "");
                if (pendingAction == Action.READ) status = null;
                else notice(text(selected != null && selected.applyMode() == ApplyMode.RESTART
                        ? "saved_restart" : "saved"), 0xFFAAFFAA);
            } else {
                notice(Component.literal(response.error()), 0xFFFFAAAA);
            }
            rebuild();
        } else if (System.nanoTime() - sentAt >= TIMEOUT) {
            pendingId = 0;
            if (pendingAction != Action.READ) {
                // 超时并不代表服务端没执行；回列表后可重新读取确认，不自动重发改动。
                values = Map.of();
                selected = null;
            }
            notice(text("timeout"), 0xFFFFAAAA);
            rebuild();
        }
    }

    private void request(Action action, String key, String value) {
        if (pendingId != 0) return;
        pendingId = voice.requestAdminConfig(action, key, value);
        pendingAction = action;
        sentAt = System.nanoTime();
        if (pendingId == 0) notice(text("unavailable"), 0xFFFFAAAA);
        else notice(text(action == Action.READ ? "loading" : "saving"), 0xFFCCD6EA);
        rebuild();
    }

    private void notice(Component message, int color) {
        status = message;
        statusColor = color;
    }

    private void rebuild() {
        setFocused(null);
        clearWidgets();
        panelWidth = Math.min(380, width - 20);
        left = (width - panelWidth) / 2;
        int panelHeight = Math.min(MAX_PANEL_HEIGHT, height - 10);
        top = (height - panelHeight) / 2;
        bottom = top + panelHeight;
        footer = bottom - 37;
        addRenderableOnly((gui, x, y, tick) -> drawPanel(gui));
        if (selected == null) buildList();
        else buildEditor();
    }

    private void buildList() {
        int listTop = top + 31;
        int perPage = Math.max(1, (footer - listTop - 24) / ROW_HEIGHT);
        totalPages = Math.max(1, (KEYS.length + perPage - 1) / perPage);
        page = Math.min(page, totalPages - 1);
        if (!values.isEmpty()) {
            for (int i = 0; i < perPage && page * perPage + i < KEYS.length; i++) {
                ConfigKey key = KEYS[page * perPage + i];
                String value = values.get(key.key());
                button(text("row", key.displayName(), display(key, value), mode(key)),
                        left, listTop + i * ROW_HEIGHT, panelWidth, value != null && pendingId == 0, () -> {
                            selected = key;
                            draft = value;
                            status = null;
                            rebuild();
                        });
            }
            button(text("previous"), left, footer - 23, 80, page > 0,
                    () -> { page--; rebuild(); });
            button(text("next"), left + panelWidth - 80, footer - 23, 80, page + 1 < totalPages,
                    () -> { page++; rebuild(); });
        }
        int half = (panelWidth - 6) / 2;
        button(text("refresh"), left, footer, half, pendingId == 0, () -> request(Action.READ, "", ""));
        button(text("back_groups"), left + panelWidth - half, footer, half, true, this::onClose);
    }

    private void buildEditor() {
        ConfigKey key = selected;
        boolean editable = pendingId == 0;
        int row = Math.min(footer - 24, Math.max(top + 43 + descriptionLines(key).size() * 11, height / 2 - 14));
        switch (key.kind()) {
            case BOOLEAN, ENUM -> button(display(key, draft), left, row, panelWidth, editable, () -> {
                if (key.kind() == ValueKind.BOOLEAN) {
                    draft = Boolean.toString(!Boolean.parseBoolean(draft));
                } else {
                    List<String> choices = key.choices();
                    draft = choices.get((choices.indexOf(draft) + 1) % choices.size());
                }
                rebuild();
            });
            default -> {
                EditBox box = new EditBox(font, left, row, panelWidth, 20, Component.literal(key.displayName()));
                box.setMaxLength(255);
                box.setValue(draft);
                if (key == ConfigKey.VOICE_HOST) {
                    String ip=voice.detectedVoiceHost();
                    box.setHint(ip.isEmpty()?text("blank_auto"):text("blank_auto_ip",ip));
                }
                box.setEditable(editable);
                box.setResponder(value -> draft = value);
                addRenderableWidget(box);
                if (editable) setInitialFocus(box);
                if ((key == ConfigKey.VOICE_HOST || key == ConfigKey.VOICE_PUBLIC_PORT) && row + 45 < footer) {
                    button(text(key == ConfigKey.VOICE_HOST ? "detect_ip" : "detect_endpoint"), left, row + 24, panelWidth, editable, () -> {
                        String host = voice.detectedVoiceHost();
                        int port = voice.detectedVoicePort();
                        if (key == ConfigKey.VOICE_HOST && !host.isBlank()) {
                            box.setValue(host);
                            notice(text(port == 0 ? "detect_host_unverified" : "detect_filled"), 0xFFFFD29B);
                        } else if (key == ConfigKey.VOICE_PUBLIC_PORT && port > 0) {
                            box.setValue(Integer.toString(port));
                            notice(text("detect_filled"), 0xFFAAFFAA);
                        } else notice(text("detect_no_result"), 0xFFFFD29B);
                    });
                }
            }
        }
        int third = (panelWidth - 8) / 3;
        button(text("save"), left, footer, third, editable, () -> request(Action.SET, key.key(), draft));
        button(text("reset"), left + third + 4, footer, third, editable,
                () -> request(Action.RESET, key.key(), ""));
        button(text("back"), left + panelWidth - third, footer, third, editable, () -> {
            selected = null;
            status = null;
            rebuild();
        });
    }

    private void button(Component label, int x, int y, int w, boolean active, Runnable run) {
        Button button = addRenderableWidget(VoiceSkin.button(x,y,w,shorten(label,w-8),run));
        button.active = active;
    }

    private Component shorten(Component label, int space) {
        String plain = label.getString();
        return font.width(plain) <= space ? label
                : Component.literal(font.plainSubstrByWidth(plain, Math.max(0, space - font.width("…"))) + "…");
    }

    private static Component display(ConfigKey key, String value) {
        if (value == null || value.isEmpty()) return text("blank");
        if (key.kind() == ValueKind.BOOLEAN) {
            return text(Boolean.parseBoolean(value) ? "on" : "off");
        }
        return Component.literal(value);
    }

    private static Component mode(ConfigKey key) {
        return switch (key.applyMode()) {
            case LIVE -> text("live");
            case PUSH -> text("push");
            case RESTART -> text("restart");
        };
    }

    private List<FormattedCharSequence> descriptionLines(ConfigKey key) {
        // Enum alternatives describe different choices; keep them on separate lines before width wrapping.
        String description = key.kind() == ValueKind.ENUM ? key.description().replace('；', '\n').replace(';', '\n') : key.description();
        var lines = new java.util.ArrayList<FormattedCharSequence>();
        for (String line : description.split("\n")) lines.addAll(font.split(Component.literal(line), panelWidth - 12));
        return lines;
    }

    private void drawPanel(GuiGraphics gui) {
        gui.fill(0, 0, width, height, 0x660B0E14);
        VoiceSkin.panel(gui,"panel_server",left-5,top,left+panelWidth+5,bottom,0xF31D2533,voice.clientSettings().panelOpacity());
        int center = width / 2;
        VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, selected == null ? title : text("edit", selected.displayName()),
                center, top + 10, 0xFFFFFFFF);
        if (selected != null) {
            VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, selected.key() + " · " + mode(selected).getString(), center, top + 26, 0xFFCCD6EA);
            int y = top + 39;
            for (var line : descriptionLines(selected)) {
                if (y + 9 >= footer - 26) break;
                VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, line, center, y, 0xFFCCD6EA);
                y += 11;
            }
        } else if (!values.isEmpty()) {
            VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, (page + 1) + " / " + totalPages, center, footer - 17, 0xFFCCD6EA);
        }
        if (status != null) VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, shorten(status, panelWidth), center, bottom - 12, statusColor);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(minecraft.player == null ? null : parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    static Component text(String key, Object... args) {
        return Component.translatable("screen.xiaozhi_voice.config." + key, args);
    }
}
