package com.xiaozhi.voice.mc.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;

/** Version-specific writer for the vanilla text-background vertex format. */
final class CaptionBubbleVertex {
    private CaptionBubbleVertex() {}

    static void put(VertexConsumer vertices, Matrix4f matrix, float x, float y, float z, int argb) {
        vertices.addVertex(matrix, x, y, z).setColor(argb).setLight(LightTexture.FULL_BRIGHT);
    }
}
