package com.xiaozhi.voice.audio.util;

import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/** 线程工具。改编自 MC-U-Team/Voice-Chat（Apache-2.0）。 */
public final class ThreadUtil {

    private ThreadUtil() {
    }

    /** 创建守护线程工厂，线程随 JVM 退出而结束。 */
    public static ThreadFactory daemonFactory(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * 睡眠指定毫秒。
     *
     * <p>中断时保留中断标志并返回，不抛异常——音频线程被中断属于正常关闭流程，
     * 抛 {@code AssertionError} 会让线程池吞掉异常难以排查（原实现的问题）。
     */
    public static void sleep(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
