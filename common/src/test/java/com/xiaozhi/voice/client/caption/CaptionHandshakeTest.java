package com.xiaozhi.voice.client.caption;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.OpusDecoder;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class CaptionHandshakeTest {
    private static final long MS = 1_000_000L;
    private final AtomicLong now = new AtomicLong(1_000 * MS);
    private final UUID speaker = UUID.randomUUID();
    private final LinkedBlockingQueue<byte[]> sent = new LinkedBlockingQueue<>();
    private volatile Consumer<XfyunRtasr.Event> callback;
    private volatile boolean aborted;

    private LiveCaptions open() {
        XfyunRtasr.Open fake = (app, key, events) -> {
            callback = events;
            return new XfyunRtasr.Channel() {
                public CompletableFuture<?> audio(byte[] chunk) {
                    sent.add(chunk);
                    return CompletableFuture.completedFuture(null);
                }
                public CompletableFuture<?> finish() { return CompletableFuture.completedFuture(null); }
                public void abort() { aborted = true; }
            };
        };
        return new LiveCaptions("fixture", "fake", fake, () -> new OpusDecoder() {
            public byte[] decode(byte[] opus) {
                byte[] pcm = new byte[AudioFormat.FRAME_BYTES];
                for (int i = 0; i < pcm.length; i += 2) pcm[i] = opus[0];
                return pcm;
            }
            public void close() { }
        }, now::get);
    }

    private void started() {
        callback.accept(new XfyunRtasr.Event(XfyunRtasr.Kind.STARTED, 0, false, ""));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(2);
        assertTrue(condition.getAsBoolean());
    }

    @Test void delayedHandshakePreservesEveryFrameAndDoesNotBurst() throws Exception {
        try (var live = open()) {
            for (int i = 1; i <= 60; i++) {
                if (i > 1) now.addAndGet(20 * MS);
                live.audio(speaker, CaptionSettings.Channel.NEARBY, new byte[]{(byte) i});
                int expected = i;
                await(() -> live.diagnostics().activeStreams() == 1 && live.diagnostics().queuedFrames() == expected);
            }
            assertTrue(sent.isEmpty());
            started();
            for (int i = 1; i <= 60; i += 2) {
                byte[] chunk = sent.poll(2, TimeUnit.SECONDS);
                assertNotNull(chunk);
                assertEquals(i, chunk[638]); // last filtered sample of each 20 ms half
                assertEquals(i + 1, chunk[1278]);
                int expected = 60 - i - 1;
                await(() -> live.diagnostics().queuedFrames() == expected);
                assertTrue(sent.isEmpty());
                now.addAndGet(40 * MS);
            }
            assertTrue(live.diagnostics().handshakeMs() > 1_000);
            assertEquals(0, live.diagnostics().droppedFrames());
            assertEquals(30, live.diagnostics().sentChunks());
        }
    }

    @Test void handshakeQueueIsBoundedAndTimeoutIgnoresLateStart() throws Exception {
        try (var live = open()) {
            for (int batch = 1; batch <= 4; batch++) {
                for (int i = 0; i < 30; i++) live.audio(speaker, CaptionSettings.Channel.GROUP, new byte[]{1});
                int total = batch * 30;
                await(() -> live.diagnostics().queuedFrames() + live.diagnostics().droppedFrames() == total);
            }
            await(() -> live.diagnostics().droppedFrames() == 23);
            assertEquals(97, live.diagnostics().queuedFrames());
            now.addAndGet(1_701 * MS);
            await(() -> live.diagnostics().failure().equals("handshake_timeout"));
            assertTrue(aborted);
            started();
            assertEquals(0, live.diagnostics().queuedFrames());
            assertTrue(sent.isEmpty());
        }
    }

    @Test void muteDuringHandshakeDiscardsBufferedAudio() throws Exception {
        try (var live = open()) {
            for (int i = 0; i < 20; i++) live.audio(speaker, CaptionSettings.Channel.WHISPER, new byte[]{1});
            await(() -> live.diagnostics().activeStreams() == 1 && live.diagnostics().queuedFrames() == 20);
            live.mute(speaker, true);
            started();
            await(() -> aborted && live.diagnostics().queuedFrames() == 0);
            assertTrue(sent.isEmpty());
        }
    }
}
