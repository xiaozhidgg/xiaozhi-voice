package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.caption.CaptionSettings.Retention;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.function.IntConsumer;

final class VoiceCaptionRetentionScreen extends Screen {
    private final Screen parent;
    private final ClientManager voice;
    private int left, top, panelWidth, bottom;

    VoiceCaptionRetentionScreen(Screen parent, ClientManager voice) {
        super(text("title"));
        this.parent=parent;
        this.voice=voice;
    }
    static Component text(String key,Object... values) {
        return Component.translatable("screen.xiaozhi_voice.caption_retention."+key, values);
    }
    private Retention preferences() { return voice.clientSettings().captions().retention(); }
    @Override protected void init() {
        panelWidth=Math.min(330,width-24);
        int h=Math.min(154,height-12);
        left=(width-panelWidth)/2; top=(height-h)/2; bottom=top+h;
        addRenderableOnly((gui,mx,my,delta)->draw(gui));
        addRenderableWidget(new SettingSlider(left,top+25,panelWidth,"limit",Retention.MIN_LIMIT,Retention.MAX_LIMIT,
                preferences().limit(),v->voice.configureScreenCaptions(new Retention(v,preferences().seconds()))));
        addRenderableWidget(new SettingSlider(left,top+49,panelWidth,"duration",Retention.MIN_SECONDS,Retention.MAX_SECONDS,
                preferences().seconds(),v->voice.configureScreenCaptions(new Retention(preferences().limit(),v))));
        addRenderableWidget(VoiceSkin.button(width/2-50,bottom-26,100,text("back"),this::onClose));
    }
    private void draw(GuiGraphics gui) {
        int opacity=voice.clientSettings().panelOpacity();
        VoiceSkin.panel(gui,"panel_client",left-5,top,left+panelWidth+5,bottom,0xF01A2232,opacity);
        VoiceSkin.panelCentered(gui,opacity,font,title,width/2,top+9,0xFFFFFFFF);
        var s=preferences();
        int y=top+79;
        for(var line:font.split(text("hint",s.limit(),s.seconds()),panelWidth-8)) {
            if(y+10>bottom-30)break;
            VoiceSkin.panelText(gui,opacity,font,line,left+4,y,0xFFD1D9EB);
            y+=12;
        }
    }
    private static final class SettingSlider extends VoiceSkin.Slider {
        private final String label;
        private final int low,high;
        private final IntConsumer setter;
        SettingSlider(int x,int y,int w,String label,int low,int high,int current,IntConsumer setter) {
            super(x,y,w,20,Component.empty(),(current-low)/(double)(high-low));
            this.label=label;this.low=low;this.high=high;this.setter=setter;updateMessage();
        }
        private int number() {return low+(int)Math.round(value*(high-low));}
        @Override protected void updateMessage() {setMessage(text(label,number()));}
        @Override protected void applyValue() {setter.accept(number());}
    }
    @Override public void removed(){voice.saveClientSettings();}
    @Override public void onClose(){minecraft.setScreen(parent);}
    @Override public boolean isPauseScreen(){return false;}
}
