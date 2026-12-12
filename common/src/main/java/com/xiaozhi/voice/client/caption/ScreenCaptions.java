package com.xiaozhi.voice.client.caption;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** The HUD's only queue. One entry per utterance; no separate scrollback. */
final class ScreenCaptions {
    private record Entry(LiveCaptions.Line line, long updatedAt) {}
    private final List<Entry> entries = new ArrayList<>();
    private CaptionSettings.Retention settings = CaptionSettings.Retention.DEFAULT;
    private boolean enabled;

    synchronized void configure(boolean enabled, CaptionSettings.Retention settings, long now) {
        trim(now); // Increasing the duration must not resurrect captions that already expired.
        this.enabled = enabled;
        this.settings = settings;
        if (!enabled) entries.clear();
        else trim(now);
    }

    synchronized void update(LiveCaptions.Line line, long now) {
        if (!enabled) return;
        trim(now);
        var next = new Entry(line, now);
        // The recognizer has at most one unfinished utterance per speaker. Keep its
        // place during corrections, including when another player speaks in between.
        for (int i = 0; i < entries.size(); i++) {
            var current = entries.get(i).line();
            if (!current.finalText() && current.speaker().equals(line.speaker())) {
                entries.set(i, next);
                return;
            }
        }
        entries.add(next);
        if (entries.size() > settings.limit()) entries.remove(0);
    }

    synchronized List<LiveCaptions.Line> view(long now) {
        if (entries.isEmpty()) return List.of();
        trim(now);
        return entries.stream().map(Entry::line).toList();
    }

    synchronized void remove(UUID player) { entries.removeIf(e -> e.line().speaker().equals(player)); }
    synchronized void clear() { entries.clear(); }

    private void trim(long now) {
        long duration = TimeUnit.SECONDS.toNanos(settings.seconds());
        // Revisions can change expiry order. Only unfinished text uses the shorter live timeout.
        entries.removeIf(e -> now - e.updatedAt() >= duration
                || (!e.line().finalText() && now >= e.line().expiresAt()));
        if (entries.size() > settings.limit()) entries.subList(0, entries.size() - settings.limit()).clear();
    }
}
