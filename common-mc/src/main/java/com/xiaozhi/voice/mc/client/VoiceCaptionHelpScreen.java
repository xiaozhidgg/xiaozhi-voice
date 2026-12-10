package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/** Setup instructions for the XFYun standard service used by the current client. */
final class VoiceCaptionHelpScreen extends Screen {
    private static final String CONSOLE = "https://console.xfyun.cn/";
    private static final String API_DOC = "https://www.xfyun.cn/doc/asr/rtasr/API.html";
    private final Screen parent;
    private final ClientManager voice;
    private int left, top, panelWidth, bottom, page, linesPerPage;
    private List<FormattedCharSequence> lines = List.of();

    VoiceCaptionHelpScreen(Screen parent, ClientManager voice) {
        super(text("title"));
        this.parent = parent;
        this.voice = voice;
    }

    static Component text(String key) {
        return Component.translatable("screen.xiaozhi_voice.caption_help." + key);
    }

    @Override protected void init() {
        clearWidgets();
        setFocused(null);
        panelWidth = Math.min(385, width - 20);
        int panelHeight = Math.min(230, height - 14);
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        bottom = top + panelHeight;
        var content = new ArrayList<FormattedCharSequence>();
        for (String key : List.of("service", "step1", "step2", "step3", "step4", "troubleshoot")) {
            if (!content.isEmpty()) content.add(FormattedCharSequence.EMPTY);
            content.addAll(font.split(text(key), panelWidth - 6));
        }
        lines = content;
        linesPerPage = Math.max(1, (bottom - top - 90) / 11);
        int pages = (lines.size() + linesPerPage - 1) / linesPerPage;
        page = Math.min(page, pages - 1);
        addRenderableOnly((gui, x, y, dt) -> draw(gui, pages));
        int half = (panelWidth - 4) / 2;
        addRenderableWidget(VoiceSkin.button(left, bottom - 51, half, text("console"), () -> openLink(CONSOLE)));
        addRenderableWidget(VoiceSkin.button(left + half + 4, bottom - 51, half, text("docs"), () -> openLink(API_DOC)));
        if (pages > 1) {
            addRenderableWidget(VoiceSkin.button(left, bottom - 26, 26, Component.literal("<"), () -> { page--; init(); })).active = page > 0;
            addRenderableWidget(VoiceSkin.button(left + 30, bottom - 26, 26, Component.literal(">"), () -> { page++; init(); })).active = page + 1 < pages;
        }
        addRenderableWidget(VoiceSkin.button(left + panelWidth - 86, bottom - 26, 86, text("back"), this::onClose));
    }

    private void draw(GuiGraphics gui, int pages) {
        int opacity = voice.clientSettings().panelOpacity();
        VoiceSkin.panel(gui, "panel_client", left - 5, top, left + panelWidth + 5, bottom, 0xF01A2232, opacity);
        VoiceSkin.panelCentered(gui, opacity, font, title, width / 2, top + 9, 0xFFFFFFFF);
        int start = page * linesPerPage;
        for (int i = start; i < Math.min(lines.size(), start + linesPerPage); i++) {
            VoiceSkin.panelText(gui, opacity, font, lines.get(i), left + 3, top + 28 + (i - start) * 11, 0xFFD1D9EB);
        }
        if (pages > 1) VoiceSkin.panelText(gui, opacity, font, (page + 1) + " / " + pages, left + 63, bottom - 20, 0xFFD1D9EB);
    }

    private void openLink(String url) {
        var client = minecraft;
        client.setScreen(new ConfirmLinkScreen(confirmed -> {
            try {
                if (confirmed) Util.getPlatform().openUri(url);
            } finally {
                client.setScreen(this);
            }
        }, url, true));
    }

    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
