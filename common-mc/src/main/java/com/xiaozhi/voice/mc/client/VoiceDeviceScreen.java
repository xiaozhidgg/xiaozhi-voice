package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.ArrayList;

final class VoiceDeviceScreen extends Screen {
    private final Screen parent;
    private final ClientManager voice;
    private final boolean input;
    private int page;
    private boolean failed;
    VoiceDeviceScreen(Screen parent,ClientManager voice,boolean input) {
        super(VoiceClientSettingsScreen.text(input ? "choose_input" : "choose_output"));
        this.parent=parent; this.voice=voice; this.input=input;
    }
    @Override protected void init() {
        clearWidgets();
        int w=Math.min(350,width-24), x=(width-w)/2, h=Math.min(220,height-12), y=(height-h)/2;
        int footer=y+h-26;
        var names=new ArrayList<String>();
        names.add(""); names.addAll(input?voice.inputDevices():voice.outputDevices());
        int rows=Math.max(1,(footer-y-43)/22);
        int pages=(names.size()+rows-1)/rows;
        page=Math.max(0,Math.min(page,pages-1));
        addRenderableOnly((gui,mx,my,partial) -> {
            VoiceSkin.panel(gui,"panel_client",x-6,y,x+w+6,y+h,0xF01A2232,voice.clientSettings().panelOpacity());
            VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font,title,width/2,y+8,0xFFFFFFFF);
            if(failed) VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font,VoiceClientSettingsScreen.text("device_failed"),width/2,footer-12,0xFFFFAAAA);
        });
        for(int i=0;i<rows;i++) {
            int at=page*rows+i;
            if(at>=names.size()) break;
            String name=names.get(at);
            var text=name.isEmpty()?VoiceClientSettingsScreen.text("device_default"):Component.literal(font.plainSubstrByWidth(name,w-10));
            addRenderableWidget(VoiceSkin.button(x,y+27+i*22,w,text,() -> {
                boolean ok=input?voice.selectInputDevice(name):voice.selectOutputDevice(name);
                if(ok) { voice.saveClientSettings(); onClose(); }
                else failed=true;
            }));
        }
        addRenderableWidget(VoiceSkin.button(x,footer,24,Component.literal("<"),() -> { page--; init(); })).active=page>0;
        addRenderableWidget(VoiceSkin.button(x+28,footer,24,Component.literal(">"),() -> { page++; init(); })).active=page+1<pages;
        addRenderableWidget(VoiceSkin.button(x+56,footer,90,VoiceClientSettingsScreen.text("refresh_devices"),this::init));
        addRenderableWidget(VoiceSkin.button(x+w-90,footer,90,VoiceClientSettingsScreen.text("back_general"),this::onClose));
    }
    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
