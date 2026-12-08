package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.audio.util.AudioUtil;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.ClientVoiceSettings;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.IntConsumer;

/** Client-only controls. No setting on this screen is sent to the server. */
public final class VoiceClientSettingsScreen extends Screen {
    private static final String KEY = "screen.xiaozhi_voice.client.";
    private enum Tab { SETTINGS, VOLUME, TEST, DEBUG }
    private record Player(UUID id, String name) { }

    private final Screen parent;
    private final ClientManager voice;
    private final ClientVoiceSettings settings;
    private Tab tab = Tab.SETTINGS;
    private int left, top, content, panelWidth, footer, page, pages;
    private long saveAt;
    private Button applyCalibration;
    private Component notice = Component.empty();

    public VoiceClientSettingsScreen(Screen parent, ClientManager voice) {
        super(text("title"));
        this.parent = parent;
        this.voice = voice;
        this.settings = voice.clientSettings();
    }

    static Component text(String key, Object... args) { return Component.translatable(KEY + key, args); }

    @Override protected void init() { rebuild(); }

    private void rebuild() {
        clearWidgets();
        setFocused(null);
        panelWidth = Math.min(380, width - 24);
        left = (width - panelWidth) / 2;
        int panelHeight = Math.min(242, height - 16);
        top = (height - panelHeight) / 2;
        content = top + 56;
        footer = top + panelHeight - 28;
        addRenderableOnly((gui, x, y, partial) -> panel(gui));
        int tabWidth = (panelWidth - (Tab.values().length - 1) * 4) / Tab.values().length;
        applyCalibration = null;
        for (Tab target : Tab.values()) {
            Button control = button(text(tabKey(target)), left + (tabWidth + 4) * target.ordinal(), top + 26, tabWidth,
                    () -> open(target));
            control.active = tab != target;
        }
        switch (tab) {
            case SETTINGS -> buildSettings();
            case VOLUME -> buildVolume();
            case TEST -> buildTest();
            case DEBUG -> buildDebug();
        }
        button(text("back"), left + panelWidth - 95, footer, 95, this::onClose);
    }

    private static String tabKey(Tab target) {
        return switch (target) { case SETTINGS -> "general"; case VOLUME -> "volume"; case TEST -> "test"; case DEBUG -> "debug"; };
    }

    private void open(Tab target) {
        voice.setMicrophoneTest(false);
        notice = Component.empty();
        tab = target;
        page = 0;
        rebuild();
    }

    private void buildSettings() {
        if ("VOICE_ACTIVITY".equals(voice.effectiveActivation())) {
            addRenderableWidget(new ThresholdSlider());
        }
        button(text("activation", mode(settings.activation())), left, content, panelWidth, () -> {
            var modes = ClientVoiceSettings.Activation.values();
            settings.setActivation(modes[(settings.activation().ordinal() + 1) % modes.length]);
            changed();
            rebuild();
        });
    }

    private void buildVolume() {
        slider(left, content, panelWidth, text("microphone"), settings.microphoneVolume(), voice::setMicrophoneVolume);
        slider(left, content + 22, panelWidth, text("master"), settings.masterVolume(), settings::setMasterVolume);
        List<Player> players = new ArrayList<>();
        var connection = minecraft.getConnection();
        if (connection != null && minecraft.player != null) {
            for (var info : connection.getOnlinePlayers()) {
                var profile = info.getProfile();
                if (!minecraft.player.getUUID().equals(profile.getId()))
                    players.add(new Player(profile.getId(), profile.getName()));
            }
        }
        players.sort(Comparator.comparing(Player::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Player::id));
        int row = content + 64;
        int perPage = Math.max(1, (footer - row - 3) / 22);
        pages = Math.max(1, (players.size() + perPage - 1) / perPage);
        page = Math.min(page, pages - 1);
        if (players.isEmpty()) {
            addRenderableOnly((gui, x, y, partial) -> gui.drawString(font, text("no_players"), left, row + 4, 0xFFBFCADD));
        } else {
            for (int i = 0; i < perPage && page * perPage + i < players.size(); i++) {
                Player player = players.get(page * perPage + i);
                slider(left, row + i * 22, panelWidth, Component.literal(player.name()),
                        settings.playerVolume(player.id()), value -> settings.setPlayerVolume(player.id(), value));
            }
        }
        if (pages > 1) {
            button(Component.literal("<"), left, footer, 28, () -> { page--; rebuild(); }).active = page > 0;
            button(Component.literal(">"), left + 32, footer, 28, () -> { page++; rebuild(); }).active = page + 1 < pages;
        }
    }

    private void buildTest() {
        int half = (panelWidth - 4) / 2;
        button(text("monitor_local"), left, content, half, () -> startMonitor(ClientManager.Monitor.LOCAL));
        button(text("monitor_server"), left + half + 4, content, half, () -> startMonitor(ClientManager.Monitor.SERVER));
        button(text("calibrate"), left, content + 25, half, () -> {
            notice = voice.startCalibration() ? Component.empty() : text("mic_unavailable");
        });
        button(text("mic_stop"), left + half + 4, content + 25, half, () -> voice.setMicrophoneTest(false));
        applyCalibration = button(text("calibrate_apply"), left, footer, 111, () -> {
            if (!"READY".equals(voice.calibrationStage())) return;
            settings.setActivationThresholdDb(voice.calibrationSuggestion());
            changed();
            notice = text("calibrate_saved");
        });
        applyCalibration.active = "READY".equals(voice.calibrationStage());
    }

    private void startMonitor(ClientManager.Monitor mode) {
        if (!voice.startMonitor(mode)) notice = text(mode == ClientManager.Monitor.SERVER ? "monitor_unavailable" : "mic_unavailable");
        else notice = Component.empty();
    }

    private void drawTest(GuiGraphics gui) {
        int y = content + 53;
        var data = voice.diagnostics();
        meter(gui, y, "mic_meter", data.mic());
        gui.drawString(font, text("monitor_mode", text("monitor." + voice.monitor().name())), left, y + 23, 0xFFD1D9EB);
        Object rtt = voice.echoRttMs() < 0 ? "—" : voice.echoRttMs() + " ms";
        gui.drawString(font, text("monitor_rtt", rtt), left, y + 37, 0xFFD1D9EB);
        gui.drawString(font, text("calibration." + voice.calibrationStage(), voice.calibrationSuggestion()), left, y + 51, 0xFFE1E8F6);
        gui.drawString(font, text("monitor_note"), left, y + 69, 0xFFBFCADD);
    }

    private void buildDebug() {
        int half = (panelWidth - 4) / 2;
        button(text(settings.debug() ? "debug_on" : "debug_off"), left, content, half, () -> {
            voice.setDiagnosticsEnabled(!settings.debug());
            notice = Component.empty();
            changed();
            rebuild();
        });
        button(text(voice.isMicrophoneTesting() ? "mic_stop" : "mic_test"), left + half + 4, content, half, () -> {
            boolean start = !voice.isMicrophoneTesting();
            boolean active = voice.setMicrophoneTest(start);
            notice = start && !active ? text("mic_unavailable") : Component.empty();
            rebuild();
        }).active = settings.debug();
        button(text("copy_debug"), left, footer, 104, () -> {
            minecraft.keyboardHandler.setClipboard(voice.diagnostics().toString());
            notice = text("copied");
        }).active = settings.debug();
    }

    private void panel(GuiGraphics gui) {
        gui.fill(left - 6, top, left + panelWidth + 6, footer + 27, 0xF01A2232);
        gui.drawCenteredString(font, title, width / 2, top + 9, 0xFFFFFFFF);
        switch (tab) {
            case SETTINGS -> {
                gui.drawString(font, text("effective", mode(ClientVoiceSettings.Activation.valueOf(voice.effectiveActivation()))),
                        left, content + 29, 0xFFE1E8F6);
                boolean manual = "VOICE_ACTIVITY".equals(voice.effectiveActivation());
                if (manual) gui.drawString(font, text("threshold_note"), left, content + 74, 0xFFBFCADD);
                gui.drawString(font, text("local_note"), left, content + (manual ? 91 : 45), 0xFFBFCADD);
            }
            case VOLUME -> {
                gui.drawString(font, text("volume_note"), left, content + 48, 0xFFBFCADD);
                if (pages > 1) gui.drawString(font, (page + 1) + " / " + pages, left + 68, footer + 6, 0xFFE1E8F6);
            }
            case TEST -> drawTest(gui);
            case DEBUG -> drawDiagnostics(gui);
        }
        if (!notice.getString().isEmpty()) gui.drawCenteredString(font, notice, width / 2, footer - 12, 0xFFFFCA85);
    }

    private void drawDiagnostics(GuiGraphics gui) {
        int y = content + 28;
        if (!settings.debug()) {
            gui.drawString(font, text("debug_note"), left, y, 0xFFBFCADD);
            return;
        }
        var data = voice.diagnostics();
        meter(gui, y, "mic_meter", data.mic());
        meter(gui, y + 19, "output_meter", data.output());
        var udp = data.udp();
        Object rtt = udp.keepAliveRttMs() < 0 ? "—" : udp.keepAliveRttMs() + " ms";
        gui.drawString(font, text("link", text("state." + data.state().name()), rtt), left, y + 40, 0xFFD1D9EB);
        gui.drawString(font, text("frames", data.txAttempts(), udp.received(), udp.queued()), left, y + 53, 0xFFD1D9EB);
        gui.drawString(font, text("drops", udp.queueDrops(), data.playbackDrops(), data.unknownSpeakerFrames()), left, y + 66, 0xFFD1D9EB);
        gui.drawString(font, text("network_stats", udp.estimatedSequenceGaps(), udp.maxRttStepMs(), udp.staleDrops()), left, y + 79, 0xFFD1D9EB);
        gui.drawString(font, text("raw_mic", data.rawMicrophoneDbfs()), left, y + 92, 0xFFD1D9EB);
        gui.drawString(font, text("health." + voice.diagnosticReason()), left, y + 105, 0xFFFFCB83);
    }

    private void meter(GuiGraphics gui, int y, String label, AudioUtil.PcmLevel value) {
        gui.drawString(font, text(label, value.rmsPercent(), value.peakPercent()), left, y, 0xFFE1E8F6);
        int end = left + panelWidth;
        gui.fill(left, y + 11, end, y + 15, 0xFF354157);
        gui.fill(left, y + 11, left + panelWidth * value.rmsPercent() / 100, y + 15, 0xFF44CB9A);
        if (value.peakPercent() > 0) {
            int peak = Math.min(end - 1, left + panelWidth * value.peakPercent() / 100);
            gui.fill(peak, y + 10, peak + 1, y + 16, value.peakPercent() >= 98 ? 0xFFFF7676 : 0xFFFFCA85);
        }
    }

    private static Component mode(ClientVoiceSettings.Activation value) { return text("mode." + value.name()); }

    private Button button(Component label, int x, int y, int w, Runnable run) {
        return addRenderableWidget(Button.builder(label, b -> run.run()).bounds(x, y, w, 20).build());
    }

    private void slider(int x, int y, int w, Component label, int initial, IntConsumer setter) {
        addRenderableWidget(new VolumeSlider(x, y, w, label, initial, setter));
    }

    private final class VolumeSlider extends AbstractSliderButton {
        private final Component label;
        private final IntConsumer setter;
        VolumeSlider(int x, int y, int w, Component label, int initial, IntConsumer setter) {
            super(x, y, w, 20, Component.empty(), initial / (double) ClientVoiceSettings.MAX_VOLUME);
            this.label = label;
            this.setter = setter;
            updateMessage();
        }
        private int percent() { return (int) Math.round(value * ClientVoiceSettings.MAX_VOLUME); }
        @Override protected void updateMessage() { setMessage(text("slider", label, percent())); }
        @Override protected void applyValue() { setter.accept(percent()); changed(); }
    }

    private final class ThresholdSlider extends AbstractSliderButton {
        ThresholdSlider() {
            super(VoiceClientSettingsScreen.this.left, VoiceClientSettingsScreen.this.content + 47,
                    VoiceClientSettingsScreen.this.panelWidth, 20, Component.empty(), settings.activationThresholdDb() == 0
                    ? 0 : (settings.activationThresholdDb() + 61) / 49.0);
            updateMessage();
        }
        private int db() { int step = (int) Math.round(value * 49); return step == 0 ? 0 : step - 61; }
        @Override protected void updateMessage() {
            setMessage(text("threshold", db() == 0 ? text("threshold_auto") : Component.literal(db() + " dBFS")));
        }
        @Override protected void applyValue() { settings.setActivationThresholdDb(db()); changed(); }
    }

    private void changed() { saveAt = System.nanoTime() + 500_000_000L; }
    @Override public void tick() {
        if (minecraft.player == null) { minecraft.setScreen(null); return; }
        if (applyCalibration != null) applyCalibration.active = "READY".equals(voice.calibrationStage());
        if (saveAt != 0 && System.nanoTime() >= saveAt) {
            saveAt = 0;
            if (!voice.saveClientSettings()) notice = text("save_error");
        }
    }
    @Override public void removed() {
        voice.setMicrophoneTest(false);
        voice.saveClientSettings();
    }
    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
