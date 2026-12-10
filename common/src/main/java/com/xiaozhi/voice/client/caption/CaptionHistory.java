package com.xiaozhi.voice.client.caption;

import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Bounded, transient history of finalized remote subtitles, shared by the client and caption worker. */
final class CaptionHistory {
    private record Entry(LiveCaptions.Line line, long recordedAt) {}
    private final ArrayDeque<Entry> records = new ArrayDeque<>();
    private CaptionSettings.History settings = CaptionSettings.History.DEFAULT;

    synchronized void configure(CaptionSettings.History settings, long now) {
        this.settings = settings;
        if (!settings.enabled()) records.clear();
        else trim(now);
    }

    synchronized void add(LiveCaptions.Line line, long now) {
        if (!settings.enabled() || !line.finalText()) return;
        records.addLast(new Entry(line, now));
        trim(now);
    }

    synchronized List<LiveCaptions.Line> view(long now) {
        trim(now);
        return records.stream().map(Entry::line).toList();
    }

    synchronized void remove(UUID player) { records.removeIf(entry -> entry.line().speaker().equals(player)); }
    synchronized void clear() { records.clear(); }

    private void trim(long now) {
        long duration = TimeUnit.SECONDS.toNanos(settings.seconds());
        while (!records.isEmpty() && (records.size() > settings.limit() || now - records.peekFirst().recordedAt() >= duration)) {
            records.removeFirst();
        }
    }
}
