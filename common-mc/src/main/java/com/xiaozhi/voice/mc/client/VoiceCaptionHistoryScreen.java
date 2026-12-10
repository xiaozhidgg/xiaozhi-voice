package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.caption.CaptionSettings.History;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.function.IntConsumer;

final class VoiceCaptionHistoryScreen extends Screen {
    private final Screen parent;
    private final ClientManager voice;
    private int left, top, panelWidth, bottom, page;
    private Button previous, next;

    VoiceCaptionHistoryScreen(Screen parent, ClientManager voice) {
        super(text("title"));
        this.parent=parent;
        this.voice=voice;
    }
    static Component text(String key,Object... values) { return Component.translatable("screen.xiaozhi_voice.caption_history."+key, values); }
    private History preferences() { return voice.clientSettings().captions().history(); }
    @Override protected void init() {
        panelWidth=Math.min(385,width-24);
        int h=Math.min(241,height-12);
        left=(width-panelWidth)/2; top=(height-h)/2; bottom=top+h;
        addRenderableOnly((gui,mx,my,delta)->draw(gui));
        var toggle=VoiceSkin.button(left,top+24,panelWidth,text(preferences().enabled()?"on":"off"),this::toggle);
        addRenderableWidget(toggle);
        int half=(panelWidth-4)/2;
        addRenderableWidget(new SettingSlider(left,top+49,half,"limit",History.MIN_LIMIT,History.MAX_LIMIT,preferences().limit(),v->{
            var s=preferences();voice.configureCaptionHistory(new History(s.enabled(),v,s.seconds()));
        }));
        addRenderableWidget(new SettingSlider(left+half+4,top+49,half,"duration",History.MIN_SECONDS,History.MAX_SECONDS,preferences().seconds(),v->{
            var s=preferences();voice.configureCaptionHistory(new History(s.enabled(),s.limit(),v));
        }));
        int row=bottom-26;
        previous=addRenderableWidget(VoiceSkin.button(left,row,24,Component.literal("<"),()->page--));
        next=addRenderableWidget(VoiceSkin.button(left+28,row,24,Component.literal(">"),()->page++));
        addRenderableWidget(VoiceSkin.button(left+56,row,74,text("clear"),()->{voice.clearCaptionHistory();page=0;}));
        addRenderableWidget(VoiceSkin.button(left+panelWidth-88,row,88,text("back"),this::onClose));
        tick();
    }
    private void toggle() {
        var s=preferences(); voice.configureCaptionHistory(new History(!s.enabled(),s.limit(),s.seconds()));
        page=0;clearWidgets();setFocused(null);init();
    }
    private int perPage() {return Math.max(1,(bottom-top-121)/14);}
    private int pages(int count) {return Math.max(1,(count+perPage()-1)/perPage());}
    @Override public void tick() {
        int count=pages(voice.captionHistory().size());
        page=Math.max(0,Math.min(page,count-1));
        previous.active=page>0;next.active=page+1<count;
    }
    private void draw(GuiGraphics gui) {
        int opacity=voice.clientSettings().panelOpacity();
        VoiceSkin.panel(gui,"panel_client",left-5,top,left+panelWidth+5,bottom,0xF01A2232,opacity);
        VoiceSkin.panelCentered(gui,opacity,font,title,width/2,top+9,0xFFFFFFFF);
        VoiceSkin.panelText(gui,opacity,font,font.plainSubstrByWidth(text("memory_only").getString(),panelWidth),left,top+76,0xFFD1D9EB);
        var history=voice.captionHistory();
        int pages=pages(history.size()), visiblePage=Math.min(page,pages-1), y=top+93;
        if(history.isEmpty()) VoiceSkin.panelText(gui,opacity,font,text("empty"),left,y,0xFFD1D9EB);
        for(int i=history.size()-1-visiblePage*perPage(); i>=0 && y+10<bottom-39; i--,y+=14) {
            var value=history.get(i);
            String line=VoiceCaptionHud.captionText(value).getString();
            if(font.width(line)>panelWidth-10)line=font.plainSubstrByWidth(line,panelWidth-16)+"…";
            gui.fill(left,y,left+panelWidth,y+12,0xB6000000);
            gui.drawString(font,line,left+3,y+2,0xFF000000|voice.clientSettings().captions().color(value.channel()),false);
        }
        VoiceSkin.panelText(gui,opacity,font,(visiblePage+1)+" / "+pages,left,bottom-39,0xFFD1D9EB);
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
