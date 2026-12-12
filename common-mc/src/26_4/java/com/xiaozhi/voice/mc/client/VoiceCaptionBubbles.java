package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.caption.CaptionSettings;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.Comparator;

/** Project active voice captions into the HUD at their original world-space size. */
public final class VoiceCaptionBubbles {
    private static final int MAX_RANGE = 32;
    private static final float WORLD_UNITS_PER_PIXEL = 0.024f;
    private static final int MAX_LINE_WIDTH = 140, MAX_ROWS = 3, ROW_HEIGHT = 11;
    private static final int EDGE = 0xFF898881, PAPER = 0xFFFFFDF7;
    private static final int INK = 0xFF22201D, GREEN_INK = 0xFF275534;
    private static final double MAX_INK_LUMINANCE = (luminance(PAPER) + 0.05) / 4.5 - 0.05;

    private record Bubble(float x, float y, float depth, String text, int color) {}

    private VoiceCaptionBubbles() {}

    public static void render(GuiGraphicsExtractor gui, ClientManager voice) {
        if (gui == null || voice == null) return;
        var settings = voice.clientSettings().captions();
        if (!settings.enabled() || !settings.display().bubbles()) return;
        var mc = Minecraft.getInstance();
        if (mc.gui.hud.isHidden() || mc.player == null || mc.level == null) return;
        var captions = voice.captionLines();
        var camera = mc.gameRenderer.mainCamera();
        if (captions.isEmpty() || !camera.isInitialized() || camera.entity() == null) return;

        var origin = camera.position();
        var frustum = camera.getCullFrustum();
        var projection = camera.getViewRotationProjectionMatrix(new Matrix4f());
        float partialTick = gui.deltaTracker().getGameTimeDeltaPartialTick(false);
        float halfWidth = gui.guiWidth() * 0.5f, halfHeight = gui.guiHeight() * 0.5f;
        float focalLength = halfHeight / (float) Math.tan(Math.toRadians(camera.getFov()) * 0.5);
        var visible = new ArrayList<Bubble>(captions.size());
        long now = System.nanoTime();
        for (var line : captions) {
            if (now >= line.expiresAt()) continue;
            var player = mc.level.getPlayerByUUID(line.speaker());
            if (player == null || player == mc.player || player == camera.entity()
                    || player.isInvisible() || player.isSpectator()) continue;
            var position = player.getPosition(partialTick);
            if (position.distanceToSqr(origin) > MAX_RANGE * MAX_RANGE
                    || frustum != null && !frustum.isVisible(player.getBoundingBox().inflate(0.2, 1.3, 0.2))) continue;

            // Same camera-relative transform as GameRenderer.projectPointToScreen, retaining W for scale.
            var anchor = position.add(0, player.getBbHeight() + 0.85, 0);
            var clip = projection.transform(new Vector4f(anchor.subtract(origin).toVector3f(), 1));
            if (!clip.isFinite() || clip.w <= Camera.PROJECTION_Z_NEAR) continue;
            // The HUD has no world depth buffer. Test the tail against visual block shapes.
            var ray = new ClipContext(origin, anchor, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, camera.entity());
            if (mc.level.clip(ray).getType() != HitResult.Type.MISS) continue;
            visible.add(new Bubble((1 + clip.x / clip.w) * halfWidth, (1 - clip.y / clip.w) * halfHeight,
                    clip.w, line.text(), bubbleInk(line.channel(), settings.color(line.channel()))));
        }

        visible.sort(Comparator.comparingDouble(Bubble::depth).reversed());
        var pose = gui.pose();
        for (var bubble : visible) {
            pose.pushMatrix();
            try {
                pose.translate(bubble.x(), bubble.y());
                pose.scale(WORLD_UNITS_PER_PIXEL * focalLength / bubble.depth());
                draw(gui, mc.font, bubble.text(), bubble.color());
            } finally {
                pose.popMatrix();
            }
        }
    }

    private static int bubbleInk(CaptionSettings.Channel channel, int rgb) {
        if (rgb == CaptionSettings.defaultColor(channel)) {
            return channel == CaptionSettings.Channel.WHISPER ? GREEN_INK : INK;
        }
        // Keep custom colors as set unless they need more contrast on light paper.
        while (luminance(rgb) > MAX_INK_LUMINANCE) {
            int r = (rgb >> 16 & 255) * 3 / 4;
            int g = (rgb >> 8 & 255) * 3 / 4;
            int b = (rgb & 255) * 3 / 4;
            rgb = r << 16 | g << 8 | b;
        }
        return 0xFF000000 | rgb;
    }

    private static double luminance(int rgb) {
        return 0.2126 * linear(rgb >> 16 & 255) + 0.7152 * linear(rgb >> 8 & 255) + 0.0722 * linear(rgb & 255);
    }

    private static double linear(int value) {
        double srgb = value / 255.0;
        return srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
    }

    private static void draw(GuiGraphicsExtractor gui, Font font, String text, int color) {
        var lines = font.split(Component.literal(text), MAX_LINE_WIDTH);
        if (lines.isEmpty()) return;
        int count = Math.min(MAX_ROWS, lines.size());
        boolean truncated = count < lines.size();
        var ellipsis = FormattedCharSequence.forward("…", net.minecraft.network.chat.Style.EMPTY);
        int ellipsisWidth = truncated ? font.width(ellipsis) : 0;
        int width = 0;
        for (int i = 0; i < count; i++) {
            width = Math.max(width, font.width(lines.get(i)) + (i == count - 1 ? ellipsisWidth : 0));
        }
        int half = (width + 1) / 2 + 6;
        int top = -20 - (count - 1) * ROW_HEIGHT;
        // Stepped corners and short tail, with the paper drawn over the outline.
        gui.fill(-half + 2, top, half - 2, top + 2, EDGE);
        gui.fill(-half, top + 2, half, -7, EDGE);
        gui.fill(-half + 2, -7, half - 2, -5, EDGE);
        gui.fill(-3, -5, 3, -3, EDGE);
        gui.fill(-2, -3, 2, -1, EDGE);
        gui.fill(-1, -1, 1, 0, EDGE);
        gui.fill(-half + 3, top + 1, half - 3, -6, PAPER);
        gui.fill(-half + 1, top + 3, -half + 3, -8, PAPER);
        gui.fill(half - 3, top + 3, half - 1, -8, PAPER);
        gui.fill(-2, -6, 2, -4, PAPER);
        gui.fill(-1, -4, 1, -2, PAPER);
        for (int i = 0; i < count; i++) {
            var row = lines.get(i);
            boolean last = truncated && i == count - 1;
            int y = top + 4 + i * ROW_HEIGHT;
            int x = -(font.width(row) + (last ? ellipsisWidth : 0)) / 2;
            gui.text(font, row, x, y, color, false);
            if (last) gui.text(font, ellipsis, x + font.width(row), y, color, false);
        }
    }
}
