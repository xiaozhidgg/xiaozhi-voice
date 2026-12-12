package com.xiaozhi.voice.client;

import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import com.xiaozhi.voice.protocol.packet.udp.UdpSoundPacket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static org.junit.jupiter.api.Assertions.*;

/** 本机加密 UDP → 真实接收线程、队列和主线程任务；仅替换最后的音频设备入口。 */
class VoiceDispatchTest {
    private final VoiceClientTest.MockServer server = new VoiceClientTest.MockServer();
    private final UUID speaker = UUID.randomUUID();
    private final Thread main = Thread.currentThread();
    private final LinkedBlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
    private final List<Integer> played = new ArrayList<>();
    private Consumer<Integer> output = played::add;
    private ClientManager manager;

    private class Env extends ClientManagerTest.FakeEnv {
        @Override public InetSocketAddress mcServerAddress() { return server.address(); }
    }

    private class Scheduled extends Env {
        @Override public void scheduleVoiceTask(Runnable task) { tasks.add(task); }
    }

    @BeforeEach void start() throws IOException { server.start(); }
    @AfterEach void stop() {
        if (manager != null) manager.shutdown();
        server.stop();
    }

    private void connect(Env env) throws InterruptedException {
        manager = new ClientManager(env, env.localId) {
            @Override void playSound(UdpSoundPacket packet) {
                assertSame(main, Thread.currentThread());
                output.accept(packet.sequence());
            }
        };
        handshake();
    }

    private void handshake() throws InterruptedException {
        manager.onWelcome(new WelcomePacket(Protocol.VERSION, server.address().getPort(), "", false));
        manager.onSecret(new SecretPacket(VoiceClientTest.KEY));
        var auth = server.awaitAuth(2_000);
        assertNotNull(auth);
        server.replyAuthOk(auth.nonce());
        await(() -> { manager.tick(); return manager.state() == ClientManager.State.CONNECTED; });
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + MILLISECONDS.toNanos(2_000);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) fail("Timed out waiting for UDP");
            Thread.sleep(1);
        }
    }

    private void send(int sequence) { server.sendSound(speaker, sequence, new byte[80], 1, 48); }
    private Runnable nextTask() throws InterruptedException {
        Runnable task = tasks.poll(2_000, MILLISECONDS);
        assertNotNull(task);
        return task;
    }

    @Test void burstCoalescesAndArrivalDuringDrainGetsOneMoreWakeupWithoutTick() throws Exception {
        connect(new Scheduled());
        send(1);
        send(2);
        await(() -> manager.diagnostics().udp().queued() == 2);
        Runnable first = nextTask();
        assertTrue(tasks.isEmpty() && played.isEmpty());
        output = seq -> {
            played.add(seq);
            if (seq == 1) {
                send(3);
                try { await(() -> !tasks.isEmpty() && manager.diagnostics().udp().queued() == 2); }
                catch (InterruptedException e) { throw new AssertionError(e); }
            }
        };
        first.run();
        assertEquals(List.of(1, 2), played);
        nextTask().run();
        assertEquals(List.of(1, 2, 3), played);
        manager.tick();
        assertEquals(3, played.size());
        assertTrue(tasks.isEmpty());
    }

    @Test void sustainedWakeupsHandOffToTickAndRecover() throws Exception {
        connect(new Scheduled());
        int limit = ClientManager.MAX_PLAYBACK_WAKEUPS_PER_TICK;
        for (int i = 0; i < limit; i++) {
            send(i);
            nextTask().run();
        }
        send(limit);
        send(limit + 1);
        await(() -> manager.diagnostics().udp().queued() == 2);
        assertTrue(tasks.isEmpty());
        manager.tick();
        assertEquals(limit + 2, played.size());
        send(limit + 2);
        nextTask().run();
        assertEquals(limit + 3, played.size());
    }

    @Test void oldTaskCannotDrainNextConnectionOrAccessClosedOutput() throws Exception {
        connect(new Scheduled());
        send(1);
        Runnable old = nextTask();
        manager.onError(ErrorPacket.of(ErrorPacket.ErrorCode.AUTH_FAILED, "断线"));
        handshake();
        send(2);
        Runnable current = nextTask();
        old.run();
        assertTrue(played.isEmpty());
        current.run();
        assertEquals(List.of(2), played);
        send(3);
        Runnable late = nextTask();
        manager.shutdown();
        late.run();
        assertEquals(List.of(2), played);
    }

    @Test void absentSchedulerFallsBackToTick() throws Exception {
        connect(new Env());
        for (int i = 1; i <= 2; i++) {
            send(i);
            await(() -> manager.diagnostics().udp().queued() == 1);
            manager.tick();
        }
        assertEquals(List.of(1, 2), played);
    }

    @Test void inlineReceiverMustNotRunPlaybackAndExpiredAudioIsDropped() throws Exception {
        connect(new Env() {
            @Override public void scheduleVoiceTask(Runnable task) { task.run(); tasks.add(task); }
        });
        send(1);
        nextTask(); // 接收线程已尝试内联
        assertTrue(played.isEmpty());
        manager.tick();
        assertEquals(List.of(1), played);
        send(2);
        await(() -> manager.diagnostics().udp().queued() == 1);
        Thread.sleep(220);
        manager.tick();
        assertEquals(1, manager.diagnostics().udp().staleDrops());
        assertEquals(List.of(1), played);
    }

    /**
     * XIAOZHI_VOICE_BENCH=1 gradle :common:test --tests '*VoiceDispatchTest.benchmark' --rerun-tasks --info
     * 合成帧每 20 ms 一次，主线程每 50 ms tick。纯调度：提交→主线程开始执行；
     * 本机链路：模拟服务器编码加密前→客户端 playSound 入口。均非麦克风到扬声器端到端时延，
     * 不含采集、Opus、真实网络、游戏渲染负载和 OpenAL；仅报告分布，不按墙钟时延判 CI 成败。
     */
    @Test @EnabledIfEnvironmentVariable(named = "XIAOZHI_VOICE_BENCH", matches = "1")
    void benchmark() throws Exception {
        measure(false);
        manager.shutdown();
        measure(true);
    }

    private void measure(boolean scheduled) throws Exception {
        int warmup = 25, count = 200;
        var sent = new AtomicLongArray(warmup + count);
        List<Long> udp = new ArrayList<>(), dispatch = new ArrayList<>();
        var index = new AtomicInteger();
        connect(scheduled ? new Env() {
            @Override public void scheduleVoiceTask(Runnable task) {
                long start = System.nanoTime();
                boolean sample = index.get() > warmup;
                tasks.add(() -> {
                    if (sample) dispatch.add(System.nanoTime() - start);
                    task.run();
                });
            }
        } : new Env());
        output = seq -> { if (seq >= warmup) udp.add(System.nanoTime() - sent.get(seq)); };
        var producer = Executors.newSingleThreadScheduledExecutor();
        long tick = System.nanoTime() + MILLISECONDS.toNanos(50);
        long end = tick + MILLISECONDS.toNanos(sent.length() * 20L + 500);
        try {
            producer.scheduleAtFixedRate(() -> {
                int seq = index.getAndIncrement();
                if (seq < sent.length()) {
                    sent.set(seq, System.nanoTime());
                    send(seq);
                }
            }, 0, 20, MILLISECONDS);
            while (udp.size() < count && System.nanoTime() < end) {
                long remaining = tick - System.nanoTime();
                if (remaining <= 0) {
                    manager.tick();
                    tick += MILLISECONDS.toNanos(50);
                } else {
                    var task = tasks.poll(remaining, NANOSECONDS);
                    if (task != null) task.run();
                }
            }
        } finally {
            producer.shutdownNow();
        }
        report(scheduled ? "UDP scheduled" : "UDP tick-only", udp);
        if (scheduled) report("dispatch only", dispatch);
    }

    private static void report(String name, List<Long> samples) {
        assertFalse(samples.isEmpty());
        long[] times = samples.stream().mapToLong(Long::longValue).toArray();
        Arrays.sort(times);
        int n = times.length;
        System.out.printf(Locale.ROOT, "%s n=%d p50=%.3f ms p95=%.3f ms max=%.3f ms%n", name, n,
                times[(n - 1) / 2] / 1e6, times[(int) Math.ceil(n * .95) - 1] / 1e6, times[n - 1] / 1e6);
    }
}
