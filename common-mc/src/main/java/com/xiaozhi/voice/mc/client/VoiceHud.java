package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.HudLayout;
import com.xiaozhi.voice.client.HudPosition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import java.util.List;
import java.util.UUID;

public final class VoiceHud {
    @FunctionalInterface public interface Face { void draw(GuiGraphics gui, UUID id, int x, int y); }
    record Bounds(int x, int y, int w, int h) {
        boolean contains(double px, double py) { return px >= x && px < x+w && py >= y && py < y+h; }
    }
    private record Row(ClientManager.SpeakerEntry speaker, String label) { }
    private record Layout(Bounds bounds, List<Row> rows, int rowHeight, String overflow) { }

    private static String displayName(ClientManager.SpeakerEntry speaker) {
        if (!speaker.isSelf()) {
            var connection = Minecraft.getInstance().getConnection();
            var info = connection == null ? null : connection.getPlayerInfo(speaker.uuid());
            if (info != null) return HudLayout.truncate(info.getProfile().getName());
        }
        return HudLayout.truncate(speaker.name());
    }

    private static String label(ClientManager voice, ClientManager.SpeakerEntry speaker, boolean preview) {
        var position = voice.hudPosition();
        String name = position.showNames() ? displayName(speaker) : "";
        var mode = position.targetDisplay();
        if (!speaker.isSelf() || mode == HudPosition.TargetDisplay.OFF
                || mode == HudPosition.TargetDisplay.SPEAKING_ONLY && !preview && !voice.isTalking()) return name;
        var group = voice.currentGroup();
        String target = Component.translatable("screen.xiaozhi_voice.hud." + (group != null ? "group" : voice.isWhispering() ? "whisper" : "nearby"),
                group == null ? "" : HudLayout.truncate(group.name())).getString();
        if (mode != HudPosition.TargetDisplay.TEXT) target = "[" + target + "]";
        return name.isEmpty() ? target : name + "  " + target;
    }

    private static Layout layout(ClientManager voice, int width, int height, boolean preview) {
        var pos = voice.hudPosition();
        var font = Minecraft.getInstance().font;
        var speakers = voice.speakers();
        int rowHeight = pos.showFaces() ? HudLayout.ROW_HEIGHT : 13;
        int fullRows = Math.max(1, (int) (height / (rowHeight * pos.scale())));
        int count = speakers.size() > fullRows && fullRows > 1 ? fullRows - 1 : Math.min(fullRows, speakers.size());
        String overflow = count < speakers.size() && fullRows > 1
                ? Component.translatable("screen.xiaozhi_voice.hud.more", speakers.size() - count).getString() : "";
        var rows = speakers.subList(0, count).stream().map(s -> new Row(s,label(voice,s,preview))).toList();
        int prefix = pos.showFaces() ? 21 : 3;
        int w = Math.max(18, Math.max(font.width(overflow) + 4,
                rows.stream().mapToInt(r -> r.label().isEmpty() ? 0 : prefix + font.width(r.label()) + 2).max().orElse(0)));
        w = (int)Math.ceil(w * pos.scale());
        int h = (int)Math.ceil((count + (overflow.isEmpty() ? 0 : 1)) * rowHeight * pos.scale());
        return new Layout(new Bounds(HudPosition.clampToScreen(pos.rawX(), width, w), HudPosition.clampToScreen(pos.rawY(),height,h), w,h), rows,rowHeight,overflow);
    }

    static Bounds bounds(ClientManager voice, int width, int height, boolean preview) {
        return layout(voice,width,height,preview).bounds();
    }

    public static void render(GuiGraphics gui, ClientManager voice, Face face) {
        if (voice == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof VoiceHudEditScreen editor) { editor.face = face; return; }
        if (mc.screen instanceof AbstractContainerScreen<?> || mc.options.hideGui || mc.player == null) return;
        render(gui, voice, face, false);
        if (mc.screen == null) VoiceCaptionHud.render(gui,voice);
    }

    /** Draw once after a container's background, slots, and tooltips. Does not handle input. */
    public static void renderOverContainer(Screen screen, GuiGraphics gui, ClientManager voice, Face face) {
        var mc = Minecraft.getInstance();
        if (voice == null || mc.player == null || mc.options.hideGui || mc.screen != screen
                || !(screen instanceof AbstractContainerScreen<?>)) return;
        gui.flush();
        var pose = gui.pose();
        pose.pushPose();
        try {
            pose.translate(0, 0, 400);
            render(gui, voice, face, false);
            VoiceCaptionHud.render(gui, voice);
            gui.flush();
        } finally {
            pose.popPose();
        }
    }

    static void render(GuiGraphics gui, ClientManager voice, Face face, boolean preview) {
        var layout = layout(voice,gui.guiWidth(),gui.guiHeight(),preview);
        var b = layout.bounds();
        var pos = voice.hudPosition();
        var font = Minecraft.getInstance().font;
        var pose = gui.pose();
        pose.pushPose();
        try {
            pose.translate(b.x(), b.y(), 0);
            pose.scale(pos.scale(), pos.scale(), 1);
            int y = 0;
            for (var row : layout.rows()) {
                var user = row.speaker();
                if (pos.showFaces()) {
                    if (face != null) face.draw(gui, user.uuid(), 1, y+1);
                    if (user.speaking() || user.isSelf()) gui.renderOutline(0, y, 18, 18, user.speaking() ? 0xFF55FF55 : 0x60FFFFFF);
                }
                if (!row.label().isEmpty()) gui.drawString(font, row.label(), pos.showFaces() ? 21 : 3,
                        y + (pos.showFaces() ? 5 : 2),user.speaking() ? 0xFF55FF55 : 0xFFE0E6EF);
                y += layout.rowHeight();
            }
            if (!layout.overflow().isEmpty()) gui.drawString(font,layout.overflow(),3,y+2,0xFFCAD3DF);
        } finally { pose.popPose(); }
        if (!preview) VoiceQuickControls.render(gui, b.x(),b.y()+b.h()+2);
    }
}
