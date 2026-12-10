package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.caption.CaptionSettings;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Metrics and local samples only: opening this page does not turn on transcription. */
final class VoiceCaptionDebugScreen extends Screen {
    private final Screen parent;
    private final ClientManager voice;
    private int left, top, panelWidth, bottom;
    private boolean preview, unavailable;
    private long copiedUntil;
    private net.minecraft.client.gui.components.Button micButton;

    VoiceCaptionDebugScreen(Screen parent, ClientManager voice) {
        super(text("title"));
        this.parent = parent;
        this.voice = voice;
    }

    static Component text(String key, Object... args) {
        return Component.translatable("screen.xiaozhi_voice.caption_debug." + key, args);
    }

    @Override protected void init() {
        panelWidth = Math.min(392, width - 20);
        left = (width-panelWidth)/2;
        int h = Math.min(245,height-14);
        top = (height-h)/2;
        bottom = top+h;
        addRenderableOnly((gui,mx,my,dt) -> draw(gui));
        int gap = 4, w = (panelWidth-2*gap)/3, row = bottom-26;
        micButton = addRenderableWidget(VoiceSkin.button(left,top+24,panelWidth,text("mic_start"),() -> {
            unavailable=false;
            if(voice.captionMicActive())voice.stopCaptionMicCapture();
            else {unavailable=!voice.startCaptionMicTest();if(!unavailable)preview=false;}
        }));
        addRenderableWidget(VoiceSkin.button(left,row,w,text("preview"),() -> preview = !preview));
        addRenderableWidget(VoiceSkin.button(left+w+gap,row,w,text("copy"),() -> {
            minecraft.keyboardHandler.setClipboard(voice.captionMicDiagnostics().toString());
            copiedUntil=System.nanoTime()+2_000_000_000L;
        }));
        addRenderableWidget(VoiceSkin.button(left+2*(w+gap),row,w,text("back"),this::onClose));
    }

    private void draw(GuiGraphics gui) {
        VoiceSkin.panel(gui,"panel_client",left-5,top,left+panelWidth+5,bottom,0xF01A2232,voice.clientSettings().panelOpacity());
        VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font,title,width/2,top+9,0xFFFFFFFF);
        var d=voice.captionMicDiagnostics();
        int y=top+61;
        line(gui,unavailable?text("mic_unavailable"):text(voice.captionMicActive()?"mic_running":"mic_notice"),top+47,0xFFFFBD85);
        line(gui,text("status",text("status."+d.status().name())),y,0xFFFFFFFF);
        line(gui,text("streams",d.activeStreams(),d.closingStreams(),d.queuedFrames()),y+13,0xFFD1D9EB);
        line(gui,text("frames",d.inputFrames(),d.sentChunks(),d.droppedFrames()),y+26,0xFFD1D9EB);
        line(gui,text("results",d.partialResults(),d.finalResults()),y+39,0xFFD1D9EB);
        line(gui,text("timing",ms(d.handshakeMs()),ms(d.firstTextMs())),y+52,0xFFD1D9EB);
        if(!d.failure().isEmpty()) {
            Component error=d.failure().startsWith("XF-")?Component.literal(d.failure()):text("error."+d.failure());
            line(gui,text("failure",error,ms(d.retryMs())),y+65,0xFFFFBD85);
        } else line(gui,text("note"),y+65,0xFFBFCADD);
        y+=81;
        if(voice.hasCaptionMicTest() && !preview){
            var items=voice.captionMicLines();
            if(items.isEmpty())line(gui,text(voice.captionMicActive()?"mic_speak":"mic_wait"),y,0xFFE1E8F6);
            else for(var line:font.split(Component.literal("["+voice.captionTestName()+"] "+items.get(items.size()-1).text()),panelWidth-8)) {
                if(y+10>=bottom-37)break;
                gui.fill(left,y,left+panelWidth,y+12,0xB0000000);
                gui.drawString(font,line,left+4,y+2,0xFF000000|voice.clientSettings().captions().color(CaptionSettings.Channel.NEARBY));
                y+=12;
            }
        } else if(preview) {
            for(var channel:CaptionSettings.Channel.values()) {
                if(y+10>=bottom-39)break;
                Component sample=text("sample."+channel.name());
                gui.fill(left,y,left+panelWidth,y+12,0xB0000000);
                gui.drawString(font,font.plainSubstrByWidth(sample.getString(),panelWidth-8),left+4,y+2,
                        0xFF000000|voice.clientSettings().captions().color(channel));
                y+=14;
            }
        }
        if(System.nanoTime()<copiedUntil) line(gui,text("copied"),bottom-38,0xFFA9E0AC);
    }

    private static String ms(long amount) { return amount<0?"—":amount+" ms"; }
    private void line(GuiGraphics gui,Component text,int y,int color) {
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font,font.plainSubstrByWidth(text.getString(),panelWidth),left,y,color);
    }
    @Override public void tick() {
        if(minecraft.player==null){minecraft.setScreen(null);return;}
        if(micButton!=null)micButton.setMessage(text(voice.captionMicActive()?"mic_stop":"mic_start"));
    }
    @Override public void removed() { voice.closeCaptionMicTest(); }
    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
