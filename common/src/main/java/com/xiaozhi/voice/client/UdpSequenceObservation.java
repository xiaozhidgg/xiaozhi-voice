package com.xiaozhi.voice.client;

/** Observes verified server-direction UDP packets, including bounded reordering. */
final class UdpSequenceObservation {
    private long first = -1, highest, seen;
    private volatile long unresolvedGaps;

    void received(long wireSequence) {
        if (wireSequence >= 0) return; // Older servers need not use directional sequence numbers.
        long seq = wireSequence & Long.MAX_VALUE;
        if (first == -1) { first = highest = seq; seen = 1; return; }
        if (seq > highest) {
            long advance = seq - highest;
            unresolvedGaps += advance - 1;
            seen = advance >= 64 ? 1 : (seen << advance) | 1;
            highest = seq;
        } else if (seq >= first && highest - seq < 64) {
            long bit = 1L << (highest - seq);
            if ((seen & bit) == 0) { seen |= bit; unresolvedGaps--; }
        }
    }

    long unresolvedGaps() { return unresolvedGaps; }
}
