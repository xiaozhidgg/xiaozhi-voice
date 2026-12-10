package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import java.util.ArrayList;

final class VoiceCaptionHud {
    private record Row(FormattedCharSequence text,int color) {}
    private VoiceCaptionHud(){}
    static void render(GuiGraphics gui,ClientManager voice){
        var feed=voice.captionLines();
        if(feed.isEmpty())return;
        var mc=Minecraft.getInstance();var font=mc.font;var net=mc.getConnection();
        int width=Math.min(gui.guiWidth()-16,500), bottom=gui.guiHeight()-58;
        if(width<32||bottom<12)return;
        var settings=voice.clientSettings().captions();
        var rows=new ArrayList<Row>();
        for(int i=Math.max(0,feed.size()-3);i<feed.size();i++){
            var item=feed.get(i);
            var info=net==null?null:net.getPlayerInfo(item.speaker());
            String name=info==null?item.speaker().toString().substring(0,8):info.getProfile().getName();
            var pieces=font.split(Component.literal("["+name+"] "+item.text()),width-8);
            for(int j=0;j<Math.min(3,pieces.size());j++)rows.add(new Row(pieces.get(j),0xFF000000|settings.color(item.channel())));
        }
        int first=Math.max(0,rows.size()-Math.min(7,bottom/12));
        int y=bottom-(rows.size()-first)*12;
        for(int i=first;i<rows.size();i++){
            var row=rows.get(i);int size=font.width(row.text());int x=(gui.guiWidth()-size)/2;
            gui.fill(x-3,y-1,x+size+3,y+10,0xB0000000);
            gui.drawString(font,row.text(),x,y,row.color());y+=12;
        }
    }
}
