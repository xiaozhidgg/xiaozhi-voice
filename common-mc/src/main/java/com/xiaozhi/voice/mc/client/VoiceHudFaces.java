package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.HudLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.PlayerModelPart;

import java.util.UUID;
import java.util.function.Function;

/** Use vanilla's 8x8 face and hat regions, scaled up to the independent HUD size. */
public final class VoiceHudFaces {
    private VoiceHudFaces() { }

    public static void draw(GuiGraphics gui, UUID uuid, int x, int y,
                            Function<AbstractClientPlayer, ResourceLocation> entitySkin,
                            Function<PlayerInfo, ResourceLocation> tabSkin,
                            Function<UUID, ResourceLocation> defaultSkin) {
        Minecraft mc = Minecraft.getInstance();
        var visible = mc.level == null ? null : mc.level.getPlayerByUUID(uuid);
        var player = mc.player != null && uuid.equals(mc.player.getUUID()) ? mc.player : visible;
        var clientPlayer = player instanceof AbstractClientPlayer client ? client : null;
        var connection = mc.getConnection();
        var info = connection == null ? null : connection.getPlayerInfo(uuid);
        ResourceLocation texture = clientPlayer == null ? null : entitySkin.apply(clientPlayer);
        if (texture == null && info != null) texture = tabSkin.apply(info);
        if (texture == null) texture = defaultSkin.apply(uuid);
        boolean showHat = clientPlayer == null || clientPlayer.isModelPartShown(PlayerModelPart.HAT);
        boolean upsideDown = clientPlayer != null && LivingEntityRenderer.isEntityUpsideDown(clientPlayer);
        PlayerFaceRenderer.draw(gui, texture, x, y, HudLayout.FACE_SIZE, showHat, upsideDown);
    }
}
