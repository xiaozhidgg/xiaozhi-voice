package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.caption.CaptionSettings;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

final class VoiceCaptionScreen extends Screen {
    private static final String KEY="screen.xiaozhi_voice.caption.";
    private final Screen parent;
    private final ClientManager voice;
    private final CaptionSettings settings;
    private EditBox app,secret;
    private final EditBox[] colors=new EditBox[3];
    private boolean enabled, screenCaptions, playerBubbles;
    private Button enableToggle, screenToggle, bubbleToggle;
    private String appDraft,keyDraft;
    private final String[] colorDraft=new String[3];
    private Component message=Component.empty();
    private int left,top,w,footer;
    private long noticeUntil;

    VoiceCaptionScreen(Screen parent, ClientManager voice){
        super(text("title"));this.parent=parent;this.voice=voice;settings=voice.clientSettings().captions();
        enabled=settings.enabled();appDraft=settings.appId();keyDraft=settings.apiKey();
        screenCaptions=settings.display().screen();playerBubbles=settings.display().bubbles();
        for(var c:CaptionSettings.Channel.values())colorDraft[c.ordinal()]=CaptionSettings.hex(settings.color(c));
    }
    static Component text(String key,Object... args){return Component.translatable(KEY+key,args);}
    @Override protected void init(){
        w=Math.min(385,width-24);int h=Math.min(232,height-12);left=(width-w)/2;top=(height-h)/2;footer=top+h-27;
        addRenderableOnly((gui,x,y,dt)->draw(gui));
        int half=(w-4)/2;
        var help=addRenderableWidget(VoiceSkin.button(width/2+font.width(title)/2+5,top+2,20,
                Component.literal("?"),()->minecraft.setScreen(new VoiceCaptionHelpScreen(this,voice))));
        help.setTooltip(Tooltip.create(VoiceCaptionHelpScreen.text("title")));
        enableToggle=addRenderableWidget(VoiceSkin.button(left,top+22,w,Component.empty(),()->{
            enabled=!enabled;updateDisplayButtons();
        }));
        screenToggle=addRenderableWidget(VoiceSkin.button(left,top+44,half,Component.empty(),()->{
            screenCaptions=!screenCaptions;updateDisplayButtons();
        }));
        bubbleToggle=addRenderableWidget(VoiceSkin.button(left+half+4,top+44,half,Component.empty(),()->{
            playerBubbles=!playerBubbles;updateDisplayButtons();
        }));
        updateDisplayButtons();
        app=field(left,top+89,half,text("app_id"),appDraft,false,64);
        app.setResponder(value->appDraft=value);
        secret=field(left+half+4,top+89,half,text("api_key"),keyDraft,true,128);
        secret.setResponder(value->keyDraft=value);
        for(var c:CaptionSettings.Channel.values()){
            int i=c.ordinal(), row=top+113+i*22;
            colors[i]=field(left+91,row,76,text("color."+c.name()),colorDraft[i],false,7);
            colors[i].setResponder(v->colorDraft[i]=v);
            addRenderableWidget(VoiceSkin.button(left+w-64,row,64,text("reset_color"),()->colors[i].setValue(CaptionSettings.hex(CaptionSettings.defaultColor(c)))));
        }
        int third = (w - 8) / 3;
        addRenderableWidget(VoiceSkin.button(left,footer,third,text("save"),this::save));
        addRenderableWidget(VoiceSkin.button(left+third+4,footer,third,VoiceCaptionRetentionScreen.text("title"),
                ()->minecraft.setScreen(new VoiceCaptionRetentionScreen(this,voice))));
        addRenderableWidget(VoiceSkin.button(left+2*(third+4),footer,third,text("back"),this::onClose));
    }
    private void updateDisplayButtons(){
        enableToggle.setMessage(text(enabled?"on":"off"));
        screenToggle.setMessage(text("display.screen",Component.translatable(screenCaptions?"options.on":"options.off")));
        bubbleToggle.setMessage(text("display.bubbles",Component.translatable(playerBubbles?"options.on":"options.off")));
        screenToggle.active=enabled;
        bubbleToggle.active=enabled;
    }
    private EditBox field(int x,int y,int size,Component label,String value,boolean masked,int max){
        EditBox box=masked?new EditBox(font,x,y,size,20,label){
            @Override public void updateWidgetNarration(NarrationElementOutput output){output.add(NarratedElementType.TITLE,label);}
            @Override public boolean keyPressed(int key,int scan,int mods){return Screen.isCopy(key)||Screen.isCut(key)||super.keyPressed(key,scan,mods);}
        }:new EditBox(font,x,y,size,20,label);
        if(masked)box.setFormatter((part,offset)->FormattedCharSequence.forward("*".repeat(part.length()),Style.EMPTY));
        box.setMaxLength(max);box.setHint(label);box.setValue(value);return addRenderableWidget(box);
    }
    private void draw(GuiGraphics gui){
        VoiceSkin.panel(gui,"panel_client",left-6,top,left+w+6,footer+23,0xF01A2232,voice.clientSettings().panelOpacity());
        VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font,title,width/2,top+8,0xFFFFFFFF);
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font,font.plainSubstrByWidth(text("privacy").getString(),w),left,top+68,0xFFFFD099);
        VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font,font.plainSubstrByWidth(text("credentials_local").getString(),w),left,top+78,0xFFBFCADD);
        for(var c:CaptionSettings.Channel.values()){
            int row=top+113+c.ordinal()*22;
            VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font,text("color."+c.name()),left,row+6,0xFFE1E8F6);
            try{
                int rgb=CaptionSettings.parseColor(colorDraft[c.ordinal()]);
                gui.fill(left+175,row+1,left+w-70,row+19,0xB6000000);
                gui.drawString(font,font.plainSubstrByWidth(text("sample").getString(),Math.max(0,w-249)),left+179,row+6,0xFF000000|rgb);
            }catch(IllegalArgumentException ignored){}
        }
        if(footer>top+189){
            if (noticeUntil>0 && System.nanoTime()>=noticeUntil) { message=Component.empty();noticeUntil=0; }
            Component status=message.getString().isEmpty()?(settings.enabled()?text("status."+voice.captionStatus().name()):text("status.off")):message;
            VoiceSkin.panelText(gui,voice.clientSettings().panelOpacity(),font,font.plainSubstrByWidth(status.getString(),w),left,Math.min(footer-11,top+186),0xFFFFD099);
        }
    }
    private void save(){
        noticeUntil=System.nanoTime()+4_000_000_000L;
        String id=appDraft.trim(), key=keyDraft.trim();
        if((enabled||!id.isEmpty()||!key.isEmpty())&&!CaptionSettings.validCredentials(id,key)){
            message=text("invalid_credentials");return;
        }
        int[] rgb;
        try{rgb=java.util.Arrays.stream(colorDraft).mapToInt(CaptionSettings::parseColor).toArray();}
        catch(IllegalArgumentException invalid){message=text("invalid_color");return;}
        boolean restart=enabled!=settings.enabled()||!id.equals(settings.appId())||!key.equals(settings.apiKey());
        settings.apply(enabled,id,key,rgb[0],rgb[1],rgb[2]);
        settings.setDisplay(new CaptionSettings.Display(screenCaptions,playerBubbles));
        voice.configureScreenCaptions(settings.retention());
        if(restart)voice.refreshCaptions();
        message=text(voice.saveClientSettings()?"saved":"save_failed");
    }
    @Override public boolean isPauseScreen(){return false;}
    @Override public void onClose(){minecraft.setScreen(parent);}
}
