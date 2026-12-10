package com.xiaozhi.voice.audio.filter;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NoiseStrengthTest {
    @Test void strengthControlsActualPcmGain() {
        byte[] original = new byte[]{(byte)0xE8,3};
        var disabled=original.clone();new NoiseGate().process(disabled,false,0);
        assertArrayEquals(original,disabled);
        var medium=original.clone();new NoiseGate().process(medium,false,50);
        assertEquals(500,(medium[0]&255) | ((medium[1]&255)<<8));
        var strong=original.clone();new NoiseGate().process(strong,false,100);
        assertArrayEquals(new byte[2],strong);
    }

    @Test void disablingSuppressionDoesNotEnableVoiceActivationOnSilence() {
        var chain=new MicFilterChain();
        assertFalse(chain.process(new byte[3840],0,0,true).shouldSend());
        var ptt=chain.process(new byte[3840],0,0,false);
        assertTrue(ptt.shouldSend());assertFalse(ptt.isSpeech());
    }
}
