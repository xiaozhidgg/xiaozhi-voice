package com.xiaozhi.voice.client;

import com.xiaozhi.voice.audio.api.OpusDecoder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Main-thread only. Each remote Opus stream owns its prediction state and HUD timestamp. */
final class SpeakerDecoders {
    static final int MAX_SPEAKERS = 128;
    static final long IDLE_MS = 5_000;
    private static final long SPEAKING_MS = 500;

    private static final class Stream {
        final OpusDecoder decoder;
        long lastHeard;

        Stream(OpusDecoder decoder) { this.decoder = decoder; }
    }

    private final Supplier<OpusDecoder> factory;
    private final LinkedHashMap<UUID, Stream> streams = new LinkedHashMap<>(16, 0.75f, true);

    SpeakerDecoders(Supplier<OpusDecoder> factory) { this.factory = factory; }

    byte[] decode(UUID speaker, byte[] opus, long now) {
        Stream stream = streams.get(speaker);
        if (stream == null) {
            if (streams.size() >= MAX_SPEAKERS) remove(streams.keySet().iterator().next());
            stream = new Stream(factory.get());
            streams.put(speaker, stream);
        }
        byte[] pcm = stream.decoder.decode(opus);
        stream.lastHeard = now;
        return pcm;
    }

    List<UUID> activeSpeakers(long now, int limit) {
        List<UUID> result = new ArrayList<>();
        streams.forEach((id, stream) -> {
            if (now - stream.lastHeard <= SPEAKING_MS && result.size() < limit) result.add(id);
        });
        return result;
    }

    void expire(long now) {
        var iterator = streams.values().iterator();
        while (iterator.hasNext()) {
            Stream stream = iterator.next();
            if (now - stream.lastHeard < IDLE_MS) break; // ordered by most recent decode
            iterator.remove();
            stream.decoder.close();
        }
    }

    void remove(UUID speaker) {
        Stream stream = streams.remove(speaker);
        if (stream != null) stream.decoder.close();
    }

    void clear() {
        streams.values().forEach(stream -> stream.decoder.close());
        streams.clear();
    }
}
