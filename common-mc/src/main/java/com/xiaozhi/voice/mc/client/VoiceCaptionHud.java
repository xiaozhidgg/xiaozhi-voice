package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.client.caption.CaptionSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import java.util.ArrayList;
import java.util.List;

final class VoiceCaptionHud {
    private static final int ROW_HEIGHT=12;
    private record Row(FormattedCharSequence text,int color) {}
    private record Layout(List<Row> rows,VoiceHud.Bounds bounds,int center,int bottom) {}
    private VoiceCaptionHud(){}

    private static Layout layout(ClientManager voice,int screenWidth,int screenHeight,boolean preview){
        var mc=Minecraft.getInstance();var font=mc.font;
        int width=Math.min(screenWidth-16,500);
        var rows=new ArrayList<Row>();
        if(width<32||screenHeight<ROW_HEIGHT+4)return new Layout(rows,new VoiceHud.Bounds(0,0,0,0),0,0);
        var settings=voice.clientSettings().captions();
        if(preview) {
            addRows(rows,VoiceHudEditScreen.text("move_caption_sample"),width,settings.color(CaptionSettings.Channel.NEARBY),
                    Math.min(3,(screenHeight-4)/ROW_HEIGHT));
        } else if (!mc.options.hideGui) {
            var feed=voice.screenCaptions();
            int capacity=(screenHeight-4)/ROW_HEIGHT;
            int first=Math.max(0,feed.size()-capacity);
            // Count utterances, not wrapped rows. Reserve one row for every older visible
            // caption, giving the newest captions first use of any spare rows.
            for(int i=feed.size()-1;i>=first;i--){
                var item=feed.get(i);
                int available=capacity-rows.size()-(i-first);
                addRows(rows,captionText(item),width,settings.color(item.channel()),Math.min(3,available));
            }
        }
        if(rows.isEmpty())return new Layout(rows,new VoiceHud.Bounds(0,0,0,0),0,0);
        List<Row> visible=rows;
        int widest=visible.stream().mapToInt(row->font.width(row.text())).max().orElse(0)+8;
        int h=visible.size()*ROW_HEIGHT;
        var hud=voice.hudPosition();
        int left=Math.max(2,Math.min(hud.captionCenter(screenWidth)-widest/2,screenWidth-widest-2));
        int bottom=Math.max(h+2,Math.min(hud.captionBottom(screenHeight),screenHeight-2));
        return new Layout(visible,new VoiceHud.Bounds(left,bottom-h,widest,h),left+widest/2,bottom);
    }

    static Component captionText(com.xiaozhi.voice.client.caption.LiveCaptions.Line item) {
        var net=Minecraft.getInstance().getConnection();
        var info=net==null?null:net.getPlayerInfo(item.speaker());
        String name=info==null?item.speaker().toString().substring(0,8):info.getProfile().getName();
        return Component.literal("["+name+"] "+item.text());
    }

    private static void addRows(List<Row> rows,Component text,int width,int rgb,int available) {
        var font=Minecraft.getInstance().font;
        var pieces=font.split(text,width-8);
        if (available==1 && pieces.size()>1) {
            String shortText=font.plainSubstrByWidth(text.getString(),width-8-font.width("…"))+"…";
            rows.add(0,new Row(Component.literal(shortText).getVisualOrderText(),0xFF000000|rgb));
            return;
        }
        for(int j=Math.min(available,pieces.size())-1;j>=0;j--)rows.add(0,new Row(pieces.get(j),0xFF000000|rgb));
    }

    static VoiceHud.Bounds previewBounds(ClientManager voice,int width,int height){return layout(voice,width,height,true).bounds();}
    static void render(GuiGraphics gui,ClientManager voice){render(gui,voice,false);}
    static void render(GuiGraphics gui,ClientManager voice,boolean preview){
        var settings = voice.clientSettings().captions();
        if (!preview && (!settings.enabled() || !settings.display().screen())) return;
        var layout=layout(voice,gui.guiWidth(),gui.guiHeight(),preview);
        if(layout.rows().isEmpty())return;
        var font=Minecraft.getInstance().font;
        var bounds=layout.bounds();
        if(preview)gui.renderOutline(bounds.x()-1,bounds.y()-1,bounds.w()+2,bounds.h()+2,0xFFE9D492);
        int y=bounds.y();
        for(var row:layout.rows()){
            int size=font.width(row.text()),x=layout.center()-size/2;
            gui.fill(x-3,y-1,x+size+3,y+10,0xB0000000);
            gui.drawString(font,row.text(),x,y,row.color());
            y+=ROW_HEIGHT;
        }
    }
}
