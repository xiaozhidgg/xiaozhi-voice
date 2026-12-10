package com.xiaozhi.voice.audio.mic;

import com.xiaozhi.voice.audio.AudioFormat;
import com.xiaozhi.voice.audio.api.SafeCloseable;
import com.xiaozhi.voice.audio.util.AudioUtil;

import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;

/**
 * 麦克风采集。
 *
 * <p>改编自 MC-U-Team/Voice-Chat 的 {@code MicroData}（Apache-2.0），修改点：
 * <ul>
 *   <li>无可用设备时 {@link #read} 填充静音而非返回未初始化数据
 *       （原版直接返回原数组，内容是上一次的残留或全零，会发出噪声）</li>
 *   <li>{@link #createLine()} 失败后不再每帧重试，改为按间隔重试，避免刷日志</li>
 *   <li>关闭时释放线路并清理 Mixer</li>
 * </ul>
 */
public class Microphone implements SafeCloseable {

    private static final DataLine.Info MIC_INFO =
            new DataLine.Info(TargetDataLine.class, AudioUtil.javasoundFormat());

    /** 线路打开失败后的重试间隔（毫秒）。 */
    private static final long RETRY_INTERVAL_MS = 2_000L;

    private Mixer mixer;
    private volatile TargetDataLine line;
    private long lastFailureTime;

    private int volume = 100;
    private int multiplier = 10000;
    private volatile boolean closed;

    public Microphone(String deviceName) {
        setMixer(deviceName);
    }

    /** 列出所有可用的麦克风设备名。 */
    public static java.util.List<String> listDevices() {
        return AudioUtil.findAudioDevices(MIC_INFO);
    }

    private synchronized boolean openLine() {
        if (closed || mixer == null) {
            return false;
        }
        try {
            TargetDataLine newLine = (TargetDataLine) mixer.getLine(MIC_INFO);
            newLine.open(AudioUtil.javasoundFormat(), AudioFormat.FRAME_BYTES * 4);
            newLine.start();
            line = newLine;
            return true;
        } catch (LineUnavailableException | IllegalArgumentException e) {
            lastFailureTime = System.currentTimeMillis();
            return false;
        }
    }

    private synchronized void closeLine() {
        if (line != null) {
            try {
                line.flush();
                line.stop();
                line.close();
            } catch (Exception ignored) {
                // 关闭失败无需处理
            }
            line = null;
        }
    }

    public String getMixerName() {
        return mixer == null ? null : mixer.getMixerInfo().getName();
    }

    /** 切换麦克风设备。 */
    public void setMixer(String name) {
        if (mixer != null && mixer.getMixerInfo().getName().equals(name)) {
            return;
        }
        Mixer old = mixer;
        mixer = AudioUtil.findMixer(name, MIC_INFO);
        closeLine();
        if (old != null && !AudioUtil.hasLinesOpen(old)) {
            old.close();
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
        if (closed || mixer == null) {
            return false;
        }
        if (line != null && line.isOpen()) {
            return true;
        }
        // 刚失败过就跳过，避免每帧都尝试打开设备
        if (System.currentTimeMillis() - lastFailureTime < RETRY_INTERVAL_MS) {
            return false;
        }
        return openLine();
    }

    public void flush() {
        var current = line;
        if (current != null && current.isOpen()) {
            current.flush();
        }
    }

    /**
     * 读取一帧 PCM。
     *
     * <p>无设备时返回静音（全零），保证调用方拿到的永远是有效长度的数据。
     *
     * @param buffer 长度应为 {@link AudioFormat#FRAME_BYTES}
     * @return 同一 buffer
     */
    public byte[] read(byte[] buffer) {
        if (!isAvailable()) {
            java.util.Arrays.fill(buffer, (byte) 0);
            return buffer;
        }
        var current = line;
        if (current == null) { java.util.Arrays.fill(buffer, (byte) 0); return buffer; }
        int length = current.read(buffer, 0, buffer.length);
        if (length < buffer.length) java.util.Arrays.fill(buffer, Math.max(0, length), buffer.length, (byte) 0);
        AudioUtil.changeVolume(buffer, volume, multiplier);
        return buffer;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        closeLine();
        if (mixer != null && !AudioUtil.hasLinesOpen(mixer)) {
            mixer.close();
        }
    }
}
