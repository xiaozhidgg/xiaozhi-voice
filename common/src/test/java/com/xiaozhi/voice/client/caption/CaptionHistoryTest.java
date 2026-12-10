package com.xiaozhi.voice.client.caption;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class CaptionHistoryTest {
    @Test void recordsFinalsOnlyAndHonorsCapacityExpiryAndDisable() {
        var store = new CaptionHistory();
        var speaker = UUID.randomUUID();
        var nearby = CaptionSettings.Channel.NEARBY;
        var first = new LiveCaptions.Line(speaker, nearby, "first", true, 0);
        var second = new LiveCaptions.Line(speaker, nearby, "second", true, 0);
        var partial = new LiveCaptions.Line(speaker, nearby, "partial", false, 0);
        store.add(first, 0);
        assertTrue(store.view(0).isEmpty());
        store.configure(new CaptionSettings.History(true,1,5),0);
        store.add(first,0);store.add(partial,1);store.add(second,2);
        assertEquals(List.of(second),store.view(2));
        assertTrue(store.view(TimeUnit.SECONDS.toNanos(5)+2).isEmpty());
        store.add(first,TimeUnit.SECONDS.toNanos(6));
        store.configure(CaptionSettings.History.DEFAULT,TimeUnit.SECONDS.toNanos(6));
        assertTrue(store.view(TimeUnit.SECONDS.toNanos(6)).isEmpty());
    }

    @Test void storesPreferencesButNotText() {
        var config = new CaptionSettings();
        assertFalse(config.history().enabled());
        config.setHistory(new CaptionSettings.History(true,50,3));
        var properties = new Properties();config.write(properties);
        var copy = new CaptionSettings();copy.read(properties);
        assertEquals(new CaptionSettings.History(true,30,5),copy.history());
        assertEquals(3,properties.stringPropertyNames().stream().filter(k->k.startsWith("captions.history.")).count());
    }
}
