package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.HudPosition;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Screen owns the cursor; drawing and hit-testing use the same GUI coordinate space. */
final class VoiceHudEditScreen extends Screen {
    private final Screen parent;
    private final ClientManager voice;
    private enum Drag { NONE, AVATARS, CAPTIONS }
    private Drag dragging=Drag.NONE;
    private double dx, dy;
    VoiceHud.Face face;
    VoiceHudEditScreen(Screen parent,ClientManager voice) {
        super(text("move")); this.parent=parent;this.voice=voice;
    }
    static Component text(String key) { return Component.translatable("screen.xiaozhi_voice.hud."+key); }
    @Override protected void init() {
        addRenderableOnly((gui,x,y,dt) -> {
            var bounds=VoiceHud.bounds(voice,width,height,true);
            gui.fill(bounds.x(),bounds.y(),bounds.x()+bounds.w(),bounds.y()+bounds.h(),0xA01C2534);
            VoiceHud.render(gui,voice,face,true);
            VoiceCaptionHud.render(gui,voice,true);
            gui.drawCenteredString(font,text("move_hint"),width/2,height-53,0xFFFFFFFF);
        });
        int w=Math.min(106,(width-24)/3), x=(width-3*w-8)/2;
        addRenderableWidget(VoiceSkin.button(x,height-33,w,text("reset_avatar"),() -> { voice.hudPosition().resetPosition();voice.saveHudPosition(); }));
        addRenderableWidget(VoiceSkin.button(x+w+4,height-33,w,text("reset_caption"),() -> { voice.hudPosition().resetCaptionAnchor();voice.saveHudPosition(); }));
        addRenderableWidget(VoiceSkin.button(x+2*(w+4),height-33,w,text("done"),this::onClose));
    }
    @Override public boolean mouseClicked(double x,double y,int key) {
        if (super.mouseClicked(x,y,key)) return true;
        if (key!=0) return false;
        var captions=VoiceCaptionHud.previewBounds(voice,width,height);
        if(captions.contains(x,y)) {
            dragging=Drag.CAPTIONS;
            dx=x-(captions.x()+captions.w()/2);dy=y-(captions.y()+captions.h());
            return true;
        }
        var bounds=VoiceHud.bounds(voice,width,height,true);
        if (!bounds.contains(x,y))return false;
        dragging=Drag.AVATARS;dx=x-bounds.x();dy=y-bounds.y();return true;
    }
    @Override public boolean mouseDragged(double x,double y,int key,double deltaX,double deltaY) {
        if (dragging==Drag.NONE || key!=0) return super.mouseDragged(x,y,key,deltaX,deltaY);
        if (dragging==Drag.CAPTIONS) {
            voice.hudPosition().setCaptionAnchor((int)(x-dx),(int)(y-dy),width,height);
        } else {
            var bounds=VoiceHud.bounds(voice,width,height,true);
            voice.hudPosition().set(HudPosition.clampToScreen((int)(x-dx),width,bounds.w()),HudPosition.clampToScreen((int)(y-dy),height,bounds.h()));
        }
        return true;
    }
    @Override public boolean mouseReleased(double x,double y,int key) {
        if (dragging==Drag.NONE || key!=0) return super.mouseReleased(x,y,key);
        dragging=Drag.NONE;voice.saveHudPosition();return true;
    }
    @Override public boolean isPauseScreen(){return false;}
    @Override public void removed(){dragging=Drag.NONE;voice.saveHudPosition();}
    @Override public void onClose(){minecraft.setScreen(parent);}
}
