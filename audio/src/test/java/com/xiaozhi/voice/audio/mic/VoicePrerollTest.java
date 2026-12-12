package com.xiaozhi.voice.audio.mic;

import com.xiaozhi.voice.audio.AudioFormat;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class VoicePrerollTest {
    @Test void onlyLastFiveFramesSurviveAndAreEmittedOldestFirst() {
        var ring = new VoicePreroll();
        byte[] pcm = new byte[AudioFormat.FRAME_BYTES];
        for (int i=1;i<=7;i++) { pcm[0]=(byte)i; ring.add(pcm); }
        var sent = new ArrayList<Integer>();
        ring.drain(frame -> sent.add((int)frame[0]));
        ring.drain(frame -> fail("already drained"));
        assertEquals(List.of(3,4,5,6,7),sent);
        ring.add(pcm);
        ring.clear();
        ring.drain(frame -> fail("cleared frames cannot be sent"));
    }
}
