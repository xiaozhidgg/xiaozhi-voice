package com.xiaozhi.voice.mc.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** 26.4 no longer exposes Screen.addRenderableOnly; paint panels before interactive widgets. */
abstract class VoicePanelScreen extends Screen {
    private final List<Renderable> panels = new ArrayList<>();

    protected VoicePanelScreen(Component title) { super(title); }
    protected final void addRenderableOnly(Renderable panel) { panels.add(panel); }

    @Override protected void clearWidgets() {
        super.clearWidgets();
        panels.clear();
    }

    @Override public void extractRenderState(GuiGraphicsExtractor gui) {
        for (Renderable panel : panels) panel.extractRenderState(gui);
        super.extractRenderState(gui);
    }
}
