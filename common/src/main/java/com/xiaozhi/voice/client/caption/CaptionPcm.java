package com.xiaozhi.voice.client.caption;

import com.xiaozhi.voice.audio.AudioFormat;

/** 48 kHz stereo PCM to 16 kHz mono, with low-pass smoothing before decimation. */
final class CaptionPcm {
    private static final int[] TAPS = {1,2,3,4,5,4,3,2,1};
    private final int[] history = new int[TAPS.length];
    private int next;
    void convert(byte[] pcm, byte[] out, int offset) {
        if (pcm.length != AudioFormat.FRAME_BYTES) throw new IllegalArgumentException("Unexpected PCM frame size");
        for (int i=0,n=0;i<pcm.length;i+=4,n++) {
            int l=(short)((pcm[i]&255)|(pcm[i+1]<<8));
            int r=(short)((pcm[i+2]&255)|(pcm[i+3]<<8));
            history[next]=(l+r)/2;
            next=(next+1)%TAPS.length;
            if (n%3!=2) continue;
            int sum=0;
            for(int k=0;k<TAPS.length;k++) sum += TAPS[k]*history[(next+k)%TAPS.length];
            int s=sum/25;
            out[offset++]=(byte)s; out[offset++]=(byte)(s>>8);
        }
    }
}
