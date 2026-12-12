package com.xiaozhi.voice.client.caption;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ScreenCaptionsTest {
    private static final long SECOND = 1_000_000_000L;
    private final ScreenCaptions screen = new ScreenCaptions();
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();

    private LiveCaptions.Line line(UUID id, String text, boolean done) {
        return new LiveCaptions.Line(id, CaptionSettings.Channel.NEARBY, text, done, 2600_000_000L);
    }
    private List<String> texts(long now) {
        return screen.view(now).stream().map(LiveCaptions.Line::text).toList();
    }
    @Test void tenRecentSentencesFromOneSpeakerCanRemainOnScreen() {
        screen.configure(true, new CaptionSettings.Retention(10, 15), 0);
        for (int i=1; i<=11; i++) screen.update(line(a,"#"+i,true),i*SECOND);
        assertEquals(List.of("#2","#3","#4","#5","#6","#7","#8","#9","#10","#11"),texts(11*SECOND));
        screen.configure(true,new CaptionSettings.Retention(2,15),11*SECOND);
        assertEquals(List.of("#10","#11"), texts(11*SECOND));
        screen.configure(true,new CaptionSettings.Retention(30,15),11*SECOND);
        assertEquals(List.of("#10","#11"), texts(11*SECOND));
        assertEquals(List.of("#11"),texts(25*SECOND));
        assertTrue(texts(26*SECOND).isEmpty());
    }
    @Test void partialAndFinalShareOneSlotEvenWithInterleavedSpeakers() {
        screen.configure(true,new CaptionSettings.Retention(3,5),0);
        screen.update(line(a,"前句",true),0);
        screen.update(line(a,"你",false),1);
        screen.update(line(b,"收到",true),SECOND);
        screen.update(line(a,"你好",false),SECOND+1);
        assertEquals(List.of("前句","你好","收到"),texts(SECOND+1));
        screen.update(line(a,"你好！",true),2*SECOND);
        assertEquals(List.of("前句","你好！","收到"),texts(2*SECOND));
        assertEquals(List.of("你好！"),texts(6*SECOND));
        assertTrue(texts(7*SECOND).isEmpty());
    }
    @Test void expiryMuteAndDisableNeverBringBackEvictedText() {
        screen.configure(true,new CaptionSettings.Retention(1,2),0);
        screen.update(line(a,"old",true),0);
        screen.update(line(b,"new",false),SECOND);
        assertEquals(List.of("new"),texts(SECOND));
        assertTrue(texts(2600_000_000L).isEmpty());
        screen.update(line(a,"muted",true),3*SECOND);
        screen.remove(a);
        assertTrue(texts(3*SECOND).isEmpty());
        screen.update(line(a,"expired",true),4*SECOND);
        screen.configure(true,new CaptionSettings.Retention(5,30),6*SECOND);
        assertTrue(texts(6*SECOND).isEmpty());
        screen.update(line(a,"before",true),7*SECOND);
        screen.configure(false,new CaptionSettings.Retention(5,30),8*SECOND);
        screen.update(line(a,"off",true),9*SECOND);
        screen.configure(true,new CaptionSettings.Retention(5,30),10*SECOND);
        assertTrue(texts(10*SECOND).isEmpty());
    }
    @Test void migrateSlidersWithoutRequiringOldHistoryOptIn() {
        var p=new Properties();
        p.setProperty("captions.history.enabled","false");
        p.setProperty("captions.history.limit","10");
        p.setProperty("captions.history.seconds","15");
        var config=new CaptionSettings();config.read(p);
        assertEquals(new CaptionSettings.Retention(10,15),config.retention());
        config.setRetention(new CaptionSettings.Retention(50,0));config.write(p);
        assertFalse(p.stringPropertyNames().stream().anyMatch(k->k.startsWith("captions.history.")));
        var copy=new CaptionSettings();copy.read(p);
        assertEquals(new CaptionSettings.Retention(30,1),copy.retention());
        assertEquals(2,p.stringPropertyNames().stream().filter(k->k.startsWith("captions.screen.")).count());
    }
}
