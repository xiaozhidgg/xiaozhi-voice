package com.xiaozhi.voice.mc.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.caption.CaptionSettings;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix4f;

/** World-space view of the same active captions used by the screen overlay. */
public final class VoiceCaptionBubbles {
    private static final int MAX_RANGE = 32;
    private static final int MAX_LINE_WIDTH = 140, MAX_ROWS = 3, ROW_HEIGHT = 11;
    // Paper and shadow sampled from the hand-drawn panel_client.png.
    private static final int EDGE = 0xFF898881, PAPER = 0xFFFFFDF7;
    private static final double MAX_INK_LUMINANCE = (luminance(PAPER) + 0.05) / 4.5 - 0.05;
    private VoiceCaptionBubbles() {}

    public static void render(ClientManager voice, PoseStack pose, MultiBufferSource buffers,
                              Camera camera, Frustum frustum, float partialTick) {
        if (voice == null || pose == null || buffers == null) return;
        var settings = voice.clientSettings().captions();
        if (!settings.enabled() || !settings.display().bubbles()) return;
        var mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.player == null || mc.level == null) return;
        var origin = camera.getPosition();
        long now = System.nanoTime();
        for (var line : voice.captionLines()) {
            if (now >= line.expiresAt()) continue;
            var player = mc.level.getPlayerByUUID(line.speaker());
            if (player == null || player == mc.player || player == camera.getEntity()
                    || player.isInvisible() || player.isSpectator()) continue;
            var position = player.getPosition(partialTick);
            if (position.distanceToSqr(origin) > MAX_RANGE * MAX_RANGE
                    || frustum != null && !frustum.isVisible(player.getBoundingBox().inflate(0.2, 1.3, 0.2))) continue;
            pose.pushPose();
            try {
                pose.translate(position.x - origin.x, position.y - origin.y + player.getBbHeight() + 0.85,
                        position.z - origin.z);
                pose.mulPose(mc.getEntityRenderDispatcher().cameraOrientation());
                pose.scale(0.024f, -0.024f, 0.024f);
                draw(mc.font, buffers, pose.last().pose(), line.text(),
                        bubbleInk(line.channel(), settings.color(line.channel())));
            } finally {
                pose.popPose();
            }
        }
    }

    private static int bubbleInk(CaptionSettings.Channel channel, int rgb) {
        if (rgb == CaptionSettings.defaultColor(channel)) {
            return channel == CaptionSettings.Channel.WHISPER ? VoiceSkin.GREEN_INK : VoiceSkin.INK;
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

    private static void draw(Font font, MultiBufferSource buffers, Matrix4f matrix, String text, int color) {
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
        float half = width / 2f + 6;
        float top = -6 - 9 - (count - 1) * ROW_HEIGHT - 5;
        var bg = buffers.getBuffer(RenderType.textBackground());
        // Stepped corners and a short tail, all depth-tested like ordinary world text.
        quad(bg, matrix, -half + 2, top, half - 2, top + 2, -0.6f, EDGE);
        quad(bg, matrix, -half, top + 2, half, -7, -0.6f, EDGE);
        quad(bg, matrix, -half + 2, -7, half - 2, -5, -0.6f, EDGE);
        quad(bg, matrix, -half + 3, top + 1, half - 3, -6, -0.5f, PAPER);
        quad(bg, matrix, -half + 1, top + 3, -half + 3, -8, -0.5f, PAPER);
        quad(bg, matrix, half - 3, top + 3, half - 1, -8, -0.5f, PAPER);
        quad(bg, matrix, -3, -5, 3, -3, -0.6f, EDGE);
        quad(bg, matrix, -2, -3, 2, -1, -0.6f, EDGE);
        quad(bg, matrix, -1, -1, 1, 0, -0.6f, EDGE);
        quad(bg, matrix, -2, -6, 2, -4, -0.5f, PAPER);
        quad(bg, matrix, -1, -4, 1, -2, -0.5f, PAPER);
        for (int i = 0; i < count; i++) {
            var row = lines.get(i);
            boolean last = truncated && i == count - 1;
            float y = top + 4 + i * ROW_HEIGHT;
            float x = -(font.width(row) + (last ? ellipsisWidth : 0)) / 2f;
            font.drawInBatch(row, x, y, color, false, matrix, buffers, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
            if (last) font.drawInBatch(ellipsis, x + font.width(row), y, color, false, matrix, buffers,
                    Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
        }
    }

    private static void quad(VertexConsumer out, Matrix4f matrix, float l, float t, float r, float b, float z, int color) {
        CaptionBubbleVertex.put(out, matrix, l, t, z, color);
        CaptionBubbleVertex.put(out, matrix, l, b, z, color);
        CaptionBubbleVertex.put(out, matrix, r, b, z, color);
        CaptionBubbleVertex.put(out, matrix, r, t, z, color);
    }
}
