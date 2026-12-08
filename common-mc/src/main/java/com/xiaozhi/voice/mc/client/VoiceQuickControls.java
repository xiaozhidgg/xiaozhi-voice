package com.xiaozhi.voice.mc.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.xiaozhi.voice.client.ClientManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import java.util.function.Consumer;

/** Independent input/output toggles; never changes the current voice channel. */
public final class VoiceQuickControls {
    private static KeyMapping mute, deafen;
    private static ClientManager active;
    private static final String CATEGORY = "category.xiaozhi_voice";
    private VoiceQuickControls() { }

    public static void register(Consumer<KeyMapping> register) {
        mute = new KeyMapping("key.xiaozhi_voice.mute", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_M, CATEGORY);
        deafen = new KeyMapping("key.xiaozhi_voice.deafen", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_J, CATEGORY);
        register.accept(mute);
        register.accept(deafen);
    }

    static void handle(Minecraft mc, ClientManager voice) {
        active = voice;
        boolean mic = mute != null && mute.consumeClick(), hearing = deafen != null && deafen.consumeClick();
        if (voice == null || mc.player == null || mc.screen != null) return;
        if (mic) {
            voice.toggleMicrophoneMuted();
            mc.player.displayClientMessage(text(voice.isMicrophoneMuted() ? "muted" : "mic_on"), true);
        }
        if (hearing) {
            voice.toggleHearingDisabled();
            mc.player.displayClientMessage(text(voice.isHearingDisabled() ? "deafened" : "hearing_on"), true);
        }
    }

    public static void render(GuiGraphics gui, int x, int y) {
        var voice = active;
        if (voice == null) return;
        if (voice.isMicrophoneMuted() || voice.isHearingDisabled()) {
            String key = voice.isMicrophoneMuted() && voice.isHearingDisabled() ? "muted_deafened"
                    : voice.isMicrophoneMuted() ? "muted" : "deafened";
            var font = Minecraft.getInstance().font;
            Component label = text(key);
            gui.drawString(font, label, Math.max(2, Math.min(x, gui.guiWidth() - font.width(label) - 2)),
                    Math.max(2, Math.min(y, gui.guiHeight() - 11)), 0xFFFFCB83);
        }
    }
    private static Component text(String key) { return Component.translatable("screen.xiaozhi_voice.quick." + key); }
}
