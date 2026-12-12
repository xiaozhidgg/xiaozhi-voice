package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.HudLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.world.entity.player.PlayerModelPart;

import java.util.UUID;

/** Use vanilla's face and hat regions at the independent HUD size. */
public final class VoiceHudFaces {
    private VoiceHudFaces() {}

    public static void draw(GuiGraphicsExtractor gui, UUID uuid, int x, int y) {
        var mc = Minecraft.getInstance();
        var visible = mc.level == null ? null : mc.level.getPlayerByUUID(uuid);
        var player = mc.player != null && uuid.equals(mc.player.getUUID()) ? mc.player : visible;
        var client = player instanceof AbstractClientPlayer p ? p : null;
        var connection = mc.getConnection();
        var skin = client == null ? null : client.getSkin();
        var info = skin == null && connection != null ? connection.getPlayerInfo(uuid) : null;
        if (info != null) skin = info.getSkin();
        if (skin == null) skin = DefaultPlayerSkin.get(uuid);
        boolean showHat = client != null ? client.isModelPartShown(PlayerModelPart.HAT)
                : info == null || info.showHat();
        boolean upsideDown = client != null && client.isModelPartShown(PlayerModelPart.CAPE)
                && AvatarRenderer.isPlayerUpsideDown(client);
        PlayerFaceExtractor.extractRenderState(gui, skin.body().texturePath(), x, y,
                HudLayout.FACE_SIZE, showHat, upsideDown, -1);
    }
}
