package com.xiaozhi.voice.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MicrophoneCalibrationTest {
    @Test void recommendedLevelSeparatesSpeechFromRoomNoise() {
        var c = new MicrophoneCalibration();
        for (int i=0;i<100;i++) c.record(-58);
        assertEquals(MicrophoneCalibration.Stage.SPEAK,c.stage());
        for (int i=0;i<150;i++) c.record(-25);
        assertEquals(MicrophoneCalibration.Stage.READY,c.stage());
        assertEquals(-37,c.suggestion());
    }
    @Test void silentInputDoesNotSuggestAnUnsafeThreshold() {
        var c = new MicrophoneCalibration();
        for (int i=0;i<250;i++) c.record(-96);
        assertEquals(MicrophoneCalibration.Stage.FAILED,c.stage());
    }
}
