package com.xiaozhi.voice.mc.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.xiaozhi.voice.client.ClientVoiceSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import java.util.HashMap;
import java.util.Map;

/** Optional PNGs in the mod namespace. Missing textures retain vanilla widgets / drawn panels. */
final class VoiceSkin {
    static final int INK = 0xFF22201D, GREEN_INK = 0xFF275534;
    private static final Map<String,ResourceLocation> PATHS = new HashMap<>();
    private VoiceSkin() { }
    private static boolean draw(GuiGraphics gui, String name, int x, int y, int w, int h) {
        return draw(gui,name,x,y,w,h,1F);
    }
    private static boolean draw(GuiGraphics gui, String name, int x, int y, int w, int h, float opacity) {
        if (w <= 0 || h <= 0) return false;
        var path = PATHS.computeIfAbsent(name, n -> ResourceLocation.tryParse("xiaozhi-voice:textures/gui/" + n + ".png"));
        if (Minecraft.getInstance().getResourceManager().getResource(path).isEmpty()) return false;
        float[] previous = opacity < 1F ? RenderSystem.getShaderColor().clone() : null;
        RenderSystem.enableBlend();
        try {
            if (previous != null) gui.setColor(previous[0],previous[1],previous[2],previous[3]*opacity);
            gui.blit(path, x, y, 0f, 0f, w, h, w, h);
        } finally {
            if (previous != null) gui.setColor(previous[0],previous[1],previous[2],previous[3]);
            RenderSystem.disableBlend();
        }
        return true;
    }
    static void panel(GuiGraphics gui,String name,int x,int y,int right,int bottom,int color,int opacity) {
        if (opacity <= 0) return;
        if (!draw(gui,name,x,y,right-x,bottom-y,opacity/100F))
            gui.fill(x,y,right,bottom,ClientVoiceSettings.panelColor(color,opacity));
    }
    static void meter(GuiGraphics gui,int x,int y,int w,int h,int level) {
        int filled = w * Math.max(0,Math.min(100,level)) / 100;
        if (!draw(gui,"meter_track",x,y,w,h)) gui.fill(x,y,x+w,y+h,0xFF354157);
        if (filled==0) return;
        gui.enableScissor(x,y,x+filled,y+h);
        try {
            if (!draw(gui,"meter_fill",x,y,w,h)) gui.fill(x,y,x+w,y+h,0xFF44CB9A);
        } finally { gui.disableScissor(); }
    }
    private static int panelInk(int formerColor) {
        return switch (formerColor) {
            case 0xFFFFFFFF -> INK;
            case 0xFFAAFFAA, 0xFFA9E0AC -> GREEN_INK;
            case 0xFFFFAAAA, 0xFFFFDADA -> 0xFF8A2F2F;
            case 0xFFFFD099, 0xFFFFCA85, 0xFFFFCB83, 0xFFFFBD85, 0xFFFFD597, 0xFFFFD29B -> 0xFF68410D;
            default -> 0xFF3B3833;
        };
    }
    static void panelCentered(GuiGraphics gui,int opacity,Font font,Component text,int x,int y,int color) {
        var visual=text.getVisualOrderText();
        panelText(gui,opacity,font,visual,x-font.width(visual)/2,y,color);
    }
    static void panelCentered(GuiGraphics gui,int opacity,Font font,String text,int x,int y,int color) {
        panelCentered(gui,opacity,font,Component.literal(text),x,y,color);
    }
    static void panelCentered(GuiGraphics gui,int opacity,Font font,FormattedCharSequence text,int x,int y,int color) {
        panelText(gui,opacity,font,text,x-font.width(text)/2,y,color);
    }
    static void panelText(GuiGraphics gui,int opacity,Font font,Component text,int x,int y,int color) {
        panelText(gui,opacity,font,text.getVisualOrderText(),x,y,color);
    }
    static void panelText(GuiGraphics gui,int opacity,Font font,String text,int x,int y,int color) {
        panelText(gui,opacity,font,Component.literal(text),x,y,color);
    }
    static void panelText(GuiGraphics gui,int opacity,Font font,FormattedCharSequence text,int x,int y,int color) {
        int labelWidth=font.width(text);
        if (labelWidth==0) return;
        // Fade in a small contrast backing instead of painting eight overlapping copies of each glyph.
        int backingAlpha=Math.max(0,Math.min(200,Math.round((60-opacity)*200F/60F)));
        if (backingAlpha>0) gui.fill(x-2,y-1,x+labelWidth+2,y+font.lineHeight+1,(backingAlpha<<24)|0xFAF7F0);
        gui.drawString(font,text,x,y,panelInk(color),false);
    }
    private static void widgetLabel(GuiGraphics gui,Component text,int x,int y,int w,int h,boolean active) {
        var font=Minecraft.getInstance().font;
        gui.drawString(font,text,x+(w-font.width(text))/2,y+(h-8)/2,active?INK:0xFF141414,false);
    }
    static Button button(int x,int y,int width,Component label,Runnable action) { return new ThemedButton(x,y,width,label,action); }
    private static final class ThemedButton extends Button {
        ThemedButton(int x,int y,int width,Component label,Runnable action) {
            super(x,y,width,20,label,b -> action.run(),DEFAULT_NARRATION);
        }
        @Override public void renderWidget(GuiGraphics gui,int mouseX,int mouseY,float partial) {
            String state = !active ? "button_disabled" : isHoveredOrFocused() ? "button_highlighted" : "button";
            if (!draw(gui,state,getX(),getY(),getWidth(),getHeight())) { super.renderWidget(gui,mouseX,mouseY,partial); return; }
            widgetLabel(gui,getMessage(),getX(),getY(),getWidth(),getHeight(),active);
        }
    }
    abstract static class Slider extends AbstractSliderButton {
        Slider(int x,int y,int w,int h,Component text,double value) { super(x,y,w,h,text,value); }
        @Override public void renderWidget(GuiGraphics gui,int mouseX,int mouseY,float partial) {
            boolean focused = isHoveredOrFocused() && active;
            String track = focused ? "slider_highlighted" : "slider";
            String thumb = focused ? "slider_handle_highlighted" : "slider_handle";
            var resources = Minecraft.getInstance().getResourceManager();
            boolean complete = java.util.stream.Stream.of(track, thumb).allMatch(n -> resources.getResource(PATHS.computeIfAbsent(n,
                    k -> ResourceLocation.tryParse("xiaozhi-voice:textures/gui/"+k+".png"))).isPresent());
            if (!complete) { super.renderWidget(gui,mouseX,mouseY,partial);return; }
            draw(gui,track,getX(),getY(),getWidth(),getHeight());
            draw(gui,thumb,getX()+(int)(value*(getWidth()-8)),getY(),8,getHeight());
            widgetLabel(gui,getMessage(),getX(),getY(),getWidth(),getHeight(),active);
        }
    }
}
