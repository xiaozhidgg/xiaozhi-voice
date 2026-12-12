package com.xiaozhi.voice.audio.mic;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.SafeCloseable;
import com.xiaozhi.voice.audio.util.AudioUtil;

import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * 麦克风采集。
 *
 * <p>改编自 MC-U-Team/Voice-Chat 的 {@code MicroData}（Apache-2.0），修改点：
 * <ul>
 *   <li>无可用设备时 {@link #read} 填充静音而非返回未初始化数据
 *       （原版直接返回原数组，内容是上一次的残留或全零，会发出噪声）</li>
 *   <li>打开失败后不再每帧重试，改为按间隔重试，避免刷日志</li>
 *   <li>关闭时释放线路并清理 Mixer</li>
 * </ul>
 */
public class Microphone implements SafeCloseable {

    private static final DataLine.Info MIC_INFO =
            new DataLine.Info(TargetDataLine.class, AudioUtil.javasoundFormat());

    /** 线路打开失败后的重试间隔（毫秒）。 */
    private static final long RETRY_INTERVAL_MS = 2_000L;

    private final Function<String, Mixer> findMixer;
    private volatile Mixer mixer;
    private volatile TargetDataLine line;
    // 只在短临界区内切换所有权。驱动的 open/read/stop/close 一律在锁外。
    private CompletableFuture<Void> releasing = CompletableFuture.completedFuture(null);
    private boolean paused;
    private boolean opening;
    private long generation;
    private long lastFailureTime;

    private int volume = 100;
    private int multiplier = 10000;
    private volatile boolean closed;

    public Microphone(String deviceName) {
        this(deviceName, name -> AudioUtil.findMixer(name, MIC_INFO));
    }

    Microphone(String deviceName, Function<String, Mixer> findMixer) {
        this.findMixer = findMixer;
        this.mixer = findMixer.apply(deviceName);
    }

    /** 列出所有可用的麦克风设备名。 */
    public static java.util.List<String> listDevices() {
        return AudioUtil.findAudioDevices(MIC_INFO);
    }

    private static void release(TargetDataLine old) {
        // 即使驱动已断开或某个步骤出错，也要尝试 close。由线路隐式打开的 Mixer
        // 会随最后一条线路自动关闭；主动关闭共享 Mixer 会误伤刚打开的新线路。
        try { old.stop(); } catch (RuntimeException ignored) { }
        try { old.flush(); } catch (RuntimeException ignored) { }
        try { old.close(); } catch (RuntimeException ignored) { }
    }

    private synchronized void detach() {
        generation++;
        TargetDataLine old = line;
        line = null;
        if (old != null) releasing = CompletableFuture.runAsync(() -> release(old));
    }

    /** 立即使未完成的打开和读取失效，异步停止驱动，不阻塞游戏线程。 */
    synchronized void pause() {
        paused = true;
        detach();
    }

    synchronized void resume() {
        if (!closed) paused = false;
    }

    public String getMixerName() {
        Mixer current = mixer;
        return current == null ? null : current.getMixerInfo().getName();
    }

    /** 切换麦克风设备。 */
    public void setMixer(String name) {
        Mixer next = findMixer.apply(name);
        synchronized (this) {
            if (closed || mixer == next) return;
            detach();
            mixer = next;
            lastFailureTime = 0;
        }
    }

    public int getVolume() {
        return volume;
    }

    public void setVolume(int volume) {
        this.volume = Math.max(0, Math.min(200, volume));
        this.multiplier = AudioUtil.calculateVolumeMultiplier(this.volume);
    }

    /** 线路是否可用。不可用时按重试间隔尝试重新打开。 */
    public boolean isAvailable() {
        Mixer device;
        long session;
        synchronized (this) {
            if (closed || paused || mixer == null) return false;
            if (line != null) return true;
            if (opening || !releasing.isDone()
                    || System.currentTimeMillis() - lastFailureTime < RETRY_INTERVAL_MS) return false;
            device = mixer;
            session = generation;
            opening = true;
        }
        TargetDataLine candidate = null;
        try {
            candidate = (TargetDataLine) device.getLine(MIC_INFO);
            candidate.open(AudioUtil.javasoundFormat(), AudioFormat.FRAME_BYTES * 4);
            synchronized (this) {
                if (session != generation) return false;
            }
            candidate.start();
            synchronized (this) {
                if (session != generation) return false;
                line = candidate;
                candidate = null;
                return true;
            }
        } catch (LineUnavailableException | RuntimeException failure) {
            synchronized (this) {
                if (session == generation) lastFailureTime = System.currentTimeMillis();
            }
            return false;
        } finally {
            if (candidate != null) release(candidate);
            synchronized (this) { opening = false; }
        }
    }

    private synchronized void failed(TargetDataLine current) {
        if (line != current) return;
        lastFailureTime = System.currentTimeMillis();
        detach();
    }

    public void flush() {
        var current = line;
        if (current == null) return;
        try { current.flush(); } catch (RuntimeException failure) { failed(current); }
    }

    /** 只在 Java Sound 保证可无阻塞读取完整帧时才调用 read，不用静音补齐半帧。 */
    boolean tryRead(byte[] buffer) {
        TargetDataLine current = line;
        if (current == null) return false;
        try {
            if (!current.isOpen()) {
                failed(current);
                return false;
            }
            if (current.available() < buffer.length || current != line) return false;
            if (current.read(buffer, 0, buffer.length) != buffer.length || current != line) return false;
            AudioUtil.changeVolume(buffer, volume, multiplier);
            return true;
        } catch (RuntimeException failure) {
            failed(current);
            return false;
        }
    }

    /** 读取一帧 PCM；无设备或尚未积满一帧时返回静音。 */
    public byte[] read(byte[] buffer) {
        if (!isAvailable() || !tryRead(buffer)) Arrays.fill(buffer, (byte) 0);
        return buffer;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        pause();
    }
}
