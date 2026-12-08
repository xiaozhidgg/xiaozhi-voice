package com.xiaozhi.voice.client;

import java.util.Arrays;

/** Uses only per-frame RMS, never saves or sends the calibration audio. */
final class MicrophoneCalibration {
    enum Stage { QUIET, SPEAK, READY, FAILED }
    private final int[] quiet = new int[100], speech = new int[150];
    private int quietCount, speechCount;
    private volatile Stage stage = Stage.QUIET;
    private volatile int suggestion;
    synchronized void record(int dbfs) {
        if (stage == Stage.QUIET) {
            quiet[quietCount++] = dbfs;
            if (quietCount == quiet.length) stage = Stage.SPEAK;
        } else if (stage == Stage.SPEAK) {
            speech[speechCount++] = dbfs;
            if (speechCount == speech.length) {
                Arrays.sort(quiet); Arrays.sort(speech);
                int noise = quiet[80], voice = speech[110];
                if (voice - noise < 9 || voice < -57) { stage = Stage.FAILED; return; }
                suggestion = Math.max(-60, Math.min(-12, Math.max(noise + 6, voice - 12)));
                stage = Stage.READY;
            }
        }
    }
    Stage stage() { return stage; }
    int suggestion() { return suggestion; }
    synchronized void fail() {
        if (stage == Stage.QUIET || stage == Stage.SPEAK) stage = Stage.FAILED;
    }
}
