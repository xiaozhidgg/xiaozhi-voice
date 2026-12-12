package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.audio.util.AudioUtil;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.ClientVoiceSettings;
import net.minecraft.client.gui.GuiGraphics;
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
    private enum Tab { SETTINGS, APPEARANCE, VOLUME, TEST, DEBUG }
    private enum Subpage { MAIN, DEVICES }
    private Subpage subpage = Subpage.MAIN;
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
        if (subpage != Subpage.MAIN) {
            buildDevices();
            button(text("back_general"),left + panelWidth - 108,footer,108,this::onClose);
            return;
        }
        int tabWidth = (panelWidth - (Tab.values().length - 1) * 4) / Tab.values().length;
        applyCalibration = null;
        for (Tab target : Tab.values()) {
            Button control = button(text(tabKey(target)), left + (tabWidth + 4) * target.ordinal(), top + 26, tabWidth,
                    () -> open(target));
            control.active = tab != target;
        }
        switch (tab) {
            case SETTINGS -> buildSettings();
            case APPEARANCE -> buildAppearance();
            case VOLUME -> buildVolume();
            case TEST -> buildTest();
            case DEBUG -> buildDebug();
        }
        button(text("back"), left + panelWidth - 95, footer, 95, this::onClose);
    }

    private static String tabKey(Tab target) {
        return switch (target) { case SETTINGS -> "general"; case APPEARANCE -> "appearance"; case VOLUME -> "volume"; case TEST -> "test"; case DEBUG -> "debug"; };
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
        int noiseRow = content + ("VOICE_ACTIVITY".equals(voice.effectiveActivation()) ? 85 : 58);
        int half = (panelWidth-4)/2;
        button(text(settings.noiseSuppression() ? "noise_on" : "noise_off"), left, noiseRow, half, () -> {
            voice.setNoiseSuppression(!settings.noiseSuppression(), settings.noiseStrength());
            changed(); rebuild();
        });
        button(text(settings.aiNoiseSuppression() ? "ai_noise_on" : "ai_noise_off"), left+half+4, noiseRow, half, () -> {
            voice.setAiNoiseSuppression(!settings.aiNoiseSuppression());
            changed(); rebuild();
        }).active = settings.noiseSuppression();
        if (settings.noiseSuppression()) addRenderableWidget(new NoiseStrengthSlider(noiseRow+23));
        int row = noiseRow + (settings.noiseSuppression() ? 46 : 23);
        button(text("devices"),left,row,half,() -> openSubpage(Subpage.DEVICES));
        button(VoiceCaptionScreen.text("title"),left+half+4,row,half,() -> minecraft.setScreen(new VoiceCaptionScreen(this,voice)));
    }

    private final class NoiseStrengthSlider extends VoiceSkin.Slider {
        NoiseStrengthSlider(int y) {
            super(VoiceClientSettingsScreen.this.left,y,VoiceClientSettingsScreen.this.panelWidth,20,
                    Component.empty(),settings.noiseStrength()/100.0);
            updateMessage();
        }
        private int percent() { return (int)Math.round(value*100); }
        @Override protected void updateMessage() { setMessage(text("noise_strength",percent())); }
        @Override protected void applyValue() { voice.setNoiseSuppression(true,percent()); changed(); }
    }

    private final class PanelOpacitySlider extends VoiceSkin.Slider {
        PanelOpacitySlider(int y) {
            super(VoiceClientSettingsScreen.this.left,y,VoiceClientSettingsScreen.this.panelWidth,20,
                    Component.empty(),settings.panelOpacity()/100.0);
            updateMessage();
        }
        private int percent() { return (int)Math.round(value*100); }
        @Override protected void updateMessage() { setMessage(text("panel_opacity",percent())); }
        @Override protected void applyValue() { settings.setPanelOpacity(percent()); changed(); }
    }

    private void openSubpage(Subpage next) { subpage = next; notice = Component.empty(); rebuild(); }

    private void buildDevices() {
        int half = (panelWidth-4)/2;
        button(text("choose_input"),left,content+28,half,
                () -> minecraft.setScreen(new VoiceDeviceScreen(this,voice,true)));
        button(text("choose_output"),left+half+4,content+28,half,
                () -> minecraft.setScreen(new VoiceDeviceScreen(this,voice,false)));
        button(text("test"),left,content+83,panelWidth,() -> { subpage = Subpage.MAIN; open(Tab.TEST); });
    }

    private void buildAppearance() {
        var opacity = addRenderableWidget(new PanelOpacitySlider(content));
        opacity.setTooltip(net.minecraft.client.gui.components.Tooltip.create(text("panel_opacity_note")));
        int y = content + 23;
        var hud = voice.hudPosition();
        button(Component.translatable("screen.xiaozhi_voice.hud.identity",
                        VoiceHudEditScreen.text("identity."+hud.identityDisplay().name())),left,y,panelWidth,() -> {
            hud.nextIdentityDisplay(); voice.saveHudPosition(); rebuild();
        });
        button(VoiceHudEditScreen.text(hud.pinGroupMembers()?"pin_group_on":"pin_group_off"),left,y+23,panelWidth,() -> {
            hud.togglePinGroupMembers(); voice.saveHudPosition(); rebuild();
        });
        button(VoiceHudEditScreen.text("target_mode").copy().append(VoiceHudEditScreen.text("target."+hud.targetDisplay().name())),
                left,y+46,panelWidth,() -> { hud.nextTargetDisplay(); voice.saveHudPosition(); rebuild(); });
        addRenderableWidget(new VoiceSkin.Slider(left,y+69,panelWidth,20,Component.empty(),(hud.scalePercent()-50)/150.0) {
            { updateMessage(); }
            @Override protected void updateMessage() { setMessage(VoiceHudEditScreen.text("scale").copy().append(" "+(50+(int)Math.round(value*150))+"%")); }
            @Override protected void applyValue() { hud.setScalePercent(50+(int)Math.round(value*150)); changed(); }
        });
        button(VoiceHudEditScreen.text("move"),left,y+92,panelWidth,() -> minecraft.setScreen(new VoiceHudEditScreen(this,voice)));
    }

    private void buildVolume() {
        slider(left, content, panelWidth, text("microphone"), settings.microphoneVolume(), voice::setMicrophoneVolume);
        slider(left, content + 22, panelWidth, text("master"), settings.masterVolume(), voice::setMasterVolume);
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
            addRenderableOnly((gui, x, y, partial) -> VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("no_players"), left, row + 4, 0xFFBFCADD));
        } else {
            for (int i = 0; i < perPage && page * perPage + i < players.size(); i++) {
                Player player = players.get(page * perPage + i);
                int y = row + i*22;
                slider(left,y,panelWidth-78,Component.literal(player.name()),settings.playerVolume(player.id()),v -> voice.setPlayerVolume(player.id(),v));
                button(VoiceHudEditScreen.text(voice.isLocalMuted(player.id()) ? "unmute_player" : "mute_player"),left+panelWidth-74,y,74,() -> {
                    voice.setLocalMuted(player.id(),!voice.isLocalMuted(player.id()));rebuild();
                });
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

    private Component noiseBackend() {
        return text("noise_backend." + voice.noiseBackend());
    }

    private void drawTest(GuiGraphics gui) {
        int y = content + 53;
        var data = voice.diagnostics();
        meter(gui, y, "mic_meter", data.mic());
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("monitor_mode", text("monitor." + voice.monitor().name()), noiseBackend()), left, y + 23, 0xFFD1D9EB);
        Object rtt = voice.echoRttMs() < 0 ? "—" : voice.echoRttMs() + " ms";
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("monitor_rtt", rtt), left, y + 37, 0xFFD1D9EB);
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("calibration." + voice.calibrationStage(), voice.calibrationSuggestion()), left, y + 51, 0xFFE1E8F6);
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("monitor_note"), left, y + 69, 0xFFBFCADD);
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
        button(VoiceCaptionDebugScreen.text("title"),left+108,footer,Math.max(40,panelWidth-207),
                () -> minecraft.setScreen(new VoiceCaptionDebugScreen(this,voice)));
        button(text("copy_debug"), left, footer, 104, () -> {
            minecraft.keyboardHandler.setClipboard(voice.diagnostics().toString());
            notice = text("copied");
        }).active = settings.debug();
    }

    private void panel(GuiGraphics gui) {
        VoiceSkin.panel(gui,"panel_client",left - 6,top,left + panelWidth + 6,footer + 27,0xF01A2232,voice.clientSettings().panelOpacity());
        if (subpage != Subpage.MAIN) {
            VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font,text("devices"),width/2,top+9,0xFFFFFFFF);
            if (subpage == Subpage.DEVICES) {
                drawDeviceLine(gui,text("current_input",voice.activeInputDevice() == null ? text("device_default") : voice.activeInputDevice()),content);
                drawDeviceLine(gui,text("current_output",voice.activeOutputDevice().isEmpty() ? text("device_default") : voice.activeOutputDevice()),content+14);
                drawDeviceLine(gui,text("device_scope"),content+57);
            }
            return;
        }
        VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, title, width / 2, top + 9, 0xFFFFFFFF);
        switch (tab) {
            case SETTINGS -> {
                VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("effective", mode(ClientVoiceSettings.Activation.valueOf(voice.effectiveActivation()))),
                        left, content + 29, 0xFFE1E8F6);
                boolean manual = "VOICE_ACTIVITY".equals(voice.effectiveActivation());
                if (manual) VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("threshold_note"), left, content + 74, 0xFFBFCADD);
                if (!manual) VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("local_note"), left, content + 45, 0xFFBFCADD);
            }
            case APPEARANCE -> { /* settings are rendered by widgets */ }
            case VOLUME -> {
                VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("volume_note"), left, content + 48, 0xFFBFCADD);
                if (pages > 1) VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, (page + 1) + " / " + pages, left + 68, footer + 6, 0xFFE1E8F6);
            }
            case TEST -> drawTest(gui);
            case DEBUG -> drawDiagnostics(gui);
        }
        if (!notice.getString().isEmpty()) VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, notice, width / 2, footer - 12, 0xFFFFCA85);
    }

    private void drawDeviceLine(GuiGraphics gui,Component label,int y) {
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font,font.plainSubstrByWidth(label.getString(),panelWidth),left,y,0xFFD1D9EB);
    }

    private void drawDiagnostics(GuiGraphics gui) {
        int y = content + 28;
        if (!settings.debug()) {
            VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("debug_note"), left, y, 0xFFBFCADD);
            return;
        }
        var data = voice.diagnostics();
        meter(gui, y, "mic_meter", data.mic());
        meter(gui, y + 19, "output_meter", data.output());
        var udp = data.udp();
        Object rtt = udp.keepAliveRttMs() < 0 ? "—" : udp.keepAliveRttMs() + " ms";
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("link", text("state." + data.state().name()), rtt), left, y + 40, 0xFFD1D9EB);
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("frames", data.txAttempts(), udp.received(), udp.queued()), left, y + 53, 0xFFD1D9EB);
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("drops", udp.queueDrops(), data.playbackDrops(), data.unknownSpeakerFrames()), left, y + 66, 0xFFD1D9EB);
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("network_stats", udp.estimatedSequenceGaps(), udp.maxRttStepMs(), udp.staleDrops()), left, y + 79, 0xFFD1D9EB);
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("raw_mic", data.rawMicrophoneDbfs(), noiseBackend()), left, y + 92, 0xFFD1D9EB);
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text("health." + voice.diagnosticReason()), left, y + 105, 0xFFFFCB83);
    }

    private void meter(GuiGraphics gui, int y, String label, AudioUtil.PcmLevel value) {
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font, text(label, value.rmsPercent(), value.peakPercent()), left, y, 0xFFE1E8F6);
        int end = left + panelWidth;
        VoiceSkin.meter(gui,left,y+11,panelWidth,4,value.rmsPercent());
        if (value.peakPercent() > 0) {
            int peak = Math.min(end - 1, left + panelWidth * value.peakPercent() / 100);
            gui.fill(peak, y + 10, peak + 1, y + 16, value.peakPercent() >= 98 ? 0xFFFF7676 : 0xFFFFCA85);
        }
    }

    private static Component mode(ClientVoiceSettings.Activation value) { return text("mode." + value.name()); }

    private Button button(Component label, int x, int y, int w, Runnable run) {
        return addRenderableWidget(VoiceSkin.button(x,y,w,label,run));
    }

    private void slider(int x, int y, int w, Component label, int initial, IntConsumer setter) {
        addRenderableWidget(new VolumeSlider(x, y, w, label, initial, setter));
    }

    private final class VolumeSlider extends VoiceSkin.Slider {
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

    private final class ThresholdSlider extends VoiceSkin.Slider {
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
            voice.saveHudPosition();
            if (!voice.saveClientSettings()) notice = text("save_error");
        }
    }
    @Override public void removed() {
        voice.setMicrophoneTest(false);
        voice.saveClientSettings();
        voice.saveHudPosition();
    }
    @Override public void onClose() {
        if (subpage != Subpage.MAIN) openSubpage(Subpage.MAIN);
        else minecraft.setScreen(parent);
    }
    @Override public boolean isPauseScreen() { return false; }
}
