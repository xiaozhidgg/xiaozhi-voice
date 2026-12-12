package com.xiaozhi.voice.audio.mic;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.OpusEncoder;
import com.xiaozhi.voice.audio.filter.MicFilterChain;
import org.junit.jupiter.api.Test;

import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MicRecorderTest {
    private static final class Line {
        final CountDownLatch opening = new CountDownLatch(1);
        final CountDownLatch polled = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        final AtomicInteger frames = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();
        final AtomicInteger stops = new AtomicInteger();
        final AtomicInteger flushes = new AtomicInteger();
        final int sample;
        volatile boolean started;
        Runnable onOpen = () -> {};
        Runnable onRead = () -> {};
        java.util.function.Consumer<byte[]> fill;
        Runnable onStop = () -> {};

        Line(int sample) { this.sample = sample; }

        TargetDataLine proxy() {
            return (TargetDataLine) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{TargetDataLine.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "open" -> { opening.countDown(); onOpen.run(); yield null; }
                        case "start" -> { started = true; yield null; }
                        case "isOpen" -> closed.getCount() != 0;
                        case "available" -> {
                            polled.countDown();
                            yield frames.get() > 0 ? AudioFormat.FRAME_BYTES : AudioFormat.FRAME_BYTES - 4;
                        }
                        case "read" -> {
                            reads.incrementAndGet();
                            frames.decrementAndGet();
                            onRead.run();
                            if (fill == null) Arrays.fill((byte[]) args[0], (byte) sample);
                            else fill.accept((byte[]) args[0]);
                            yield args[2];
                        }
                        case "stop" -> { stops.incrementAndGet(); onStop.run(); yield null; }
                        case "flush" -> { flushes.incrementAndGet(); frames.set(0); yield null; }
                        case "close" -> { closed.countDown(); yield null; }
                        default -> throw new AssertionError(method);
                    });
        }
    }

    private static Microphone mic(Line... lines) {
        var remaining = new ArrayDeque<>(List.of(lines));
        Mixer mixer = (Mixer) Proxy.newProxyInstance(MicRecorderTest.class.getClassLoader(),
                new Class<?>[]{Mixer.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getLine")) return remaining.removeFirst().proxy();
                    throw new AssertionError(method);
                });
        return new Microphone(null, name -> mixer);
    }

    private static final class Encoder implements OpusEncoder {
        final CountDownLatch closed = new CountDownLatch(1);
        final AtomicInteger resets = new AtomicInteger();
        final LinkedBlockingQueue<String> settings = new LinkedBlockingQueue<>();
        @Override public void configure(String codec, int mtu) { settings.add(codec + ":" + mtu); }
        @Override public void reset() { resets.incrementAndGet(); }
        @Override public byte[] encode(byte[] pcm) {
            // 10 ms overlap-add latency can silence the first sample, not the whole 20 ms packet.
            for (byte b : pcm) if (b != 0) return new byte[]{b};
            return new byte[]{0};
        }
        @Override public byte[] silence() { return new byte[0]; }
        @Override public void close() { closed.countDown(); }
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(3, TimeUnit.SECONDS), "采集操作超时"); }
        catch (InterruptedException e) { throw new AssertionError(e); }
    }

    @Test void pushToTalkSendsFirstAndQuietFramesWithoutWaitingForVad() throws InterruptedException {
        var line = new Line(0);
        line.fill = pcm -> {
            var samples = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < AudioFormat.FRAME_SIZE; i++) {
                short x = (short) (160 * Math.cos(i * Math.PI / 120));
                samples.putShort(x).putShort(x);
            }
        };
        line.frames.set(4);
        var packets = new LinkedBlockingQueue<Integer>();
        try (var mic = mic(line); var recorder = new MicRecorder(mic, p -> packets.add((int) p[0]), new Encoder())) {
            recorder.setVadThresholdDb(-20); // 整段低于开门阈值
            recorder.start();
            for (int i = 0; i < 4; i++) {
                var sample = packets.poll(3, TimeUnit.SECONDS);
                assertNotNull(sample, "missing PTT frame " + i);
                assertNotEquals(0, sample, "PTT frame was zeroed by gate");
            }
            assertFalse(recorder.isSpeechDetected());
            recorder.stop();
            await(line.closed);
            assertTrue(packets.isEmpty());
        }
    }

    @Test void partialFramesNeverBlockReadAndVolumeZeroStopsCapture() {
        Line line = new Line(11);
        Encoder encoder = new Encoder();
        try (var mic = mic(line); var recorder = new MicRecorder(mic, packet -> fail(), encoder)) {
            recorder.start();
            await(line.polled);
            recorder.setInputVolume(0);
            recorder.start();
            await(line.closed);
            assertFalse(recorder.isRecording());
            assertFalse(mic.isAvailable());
            assertEquals(0, line.reads.get());
            assertEquals(1, line.stops.get());
            assertEquals(1, line.flushes.get());
        }
        await(encoder.closed);
    }

    @Test void closingDuringOpenDoesNotWaitForDriverOrStartStaleLine() {
        Line line = new Line(13);
        var releaseOpen = new CountDownLatch(1);
        line.onOpen = () -> await(releaseOpen);
        Encoder encoder = new Encoder();
        try (var mic = mic(line); var recorder = new MicRecorder(mic, packet -> fail(), encoder)) {
            recorder.start();
            await(line.opening);
            try {
                assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                    recorder.close();
                    mic.close();
                    recorder.start();
                });
            } finally { releaseOpen.countDown(); }
            await(line.closed);
            await(encoder.closed);
            assertFalse(line.started);
            assertFalse(recorder.isRecording());
        }
    }

    @Test void stopUnblocksDriverAndRapidRestartOnlyEmitsNewSession() throws InterruptedException {
        Line old = new Line(17), next = new Line(29);
        old.frames.set(1);
        next.frames.set(1);
        var reading = new CountDownLatch(1);
        var releaseStop = new CountDownLatch(1);
        old.onRead = () -> { reading.countDown(); await(old.closed); };
        old.onStop = () -> await(releaseStop);
        var packets = new LinkedBlockingQueue<Integer>();
        Encoder encoder = new Encoder();
        try (var mic = mic(old, next); var recorder = new MicRecorder(mic, p -> packets.add((int) p[0]),
                encoder, new MicFilterChain().disableAll()).sendSilenceFrames(true)) {
            recorder.configureEncoder("VOIP", 256);
            recorder.start();
            await(reading);
            try {
                assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                    recorder.stop();
                    recorder.start();
                    recorder.start();
                });
            } finally { releaseStop.countDown(); }
            await(old.closed);
            assertEquals(29, packets.poll(3, TimeUnit.SECONDS));
            assertEquals(2, encoder.resets.get());
            assertEquals("VOIP:256", encoder.settings.poll());
            recorder.configureEncoder("AUDIO", 512);
            next.frames.incrementAndGet();
            assertEquals(29, packets.poll(3, TimeUnit.SECONDS));
            assertEquals("AUDIO:512", encoder.settings.poll());
            assertTrue(packets.isEmpty());
            assertEquals(1, old.stops.get());
            assertEquals(1, old.flushes.get());
        }
        await(next.closed);
        await(encoder.closed);
    }
}
