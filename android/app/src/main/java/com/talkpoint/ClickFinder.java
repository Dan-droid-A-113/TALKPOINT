package com.talkpoint;

/**
 * Finds two tongue clicks in a row. Plain Java, so it can be tested with recordings.
 *
 * A tongue click is a sharp knock: it starts out of near silence, is far louder than what was
 * there before, and is gone again within a few hundredths of a second. Two of them, evenly loud,
 * with silence before, between and after, is something speech and most room noise don't do.
 */
final class ClickFinder {

    static final int RATE = 16000;
    private static final int HOP = 64;                                   // 4 ms
    private static final float MS = 1000f * HOP / RATE;
    private static final int KEEP = 512;                                 // about 2 seconds

    /** 0 ordinary, 1 for softer clicks. */
    private final float jump, floor;

    private final float[] level = new float[KEEP];                       // how loud each 4 ms was, without low rumble
    private final float[] all = new float[KEEP], dull = new float[KEEP];  // energy of each 4 ms: everything, and below about 3 kHz
    private long count;                                                  // 4 ms pieces so far
    private float last, last2, peak, sumAll, sumDull, y1, y2, x1, x2, hp;
    private int filled;
    private long first = -1, second = -1;                                // where the two clicks were
    private float firstPeak, secondPeak;
    private long quietUntil;
    static float HOLLOW = 0.30f;
    static float GAP = 500, BEFORE = 700, AFTER = 550;
    int singles;                                                         // for the try-it screen
    String why = "";                                                     // what broke the last pair, for tuning

    ClickFinder(int ease) {
        jump = ease <= 0 ? 14 : 10;
        floor = ease <= 0 ? 0.030f : 0.018f;
    }

    private float at(long i) { return i < 0 || i <= count - KEEP ? 0 : level[(int) (i % KEEP)]; }

    /** Takes the next bit of sound. True when it completed two clicks. */
    boolean feed(short[] b, int n) {
        boolean hit = false;
        for (int i = 0; i < n; i++) {
            float x = b[i] / 32768f, h = x - 1.6f * last + 0.64f * last2;     // takes away the low rumble of voices and fans
            last2 = last; last = x;
            peak = Math.max(peak, Math.abs(h));
            // A tongue click rings in the mouth, low and hollow. A mouse, a pen or a ticking clock is thinner and higher.
            float d = x - x1, y = 0.2066f * (d + 2 * x2 + hp) + 0.3695f * y1 - 0.1958f * y2;
            hp = x2; x2 = d; y2 = y1; y1 = y; x1 = x;
            sumAll += d * d; sumDull += y * y;
            if (++filled < HOP) continue;
            int at = (int) (count % KEEP);
            level[at] = peak; all[at] = sumAll; dull[at] = sumDull;
            count++;
            filled = 0; peak = sumAll = sumDull = 0;
            hit |= look();
        }
        return hit;
    }

    private float loudest(long from, long to) { float m = 0; for (long i = from; i < to; i++) m = Math.max(m, at(i)); return m; }
    private float usual(long from, long to) { float s = 0; int k = 0; for (long i = from; i < to; i++) { s += at(i); k++; } return k == 0 ? 0 : s / k; }
    /** How much of a click is low and hollow, 0 to 1. */
    private float hollow(long c) {
        float a = 1e-9f, d = 0;
        for (long i = c - 1; i < c + 5; i++) { a += all[(int) (i % KEEP)]; d += dull[(int) (i % KEEP)]; }
        return d / a;
    }
    private static long hops(float ms) { return Math.round(ms / MS); }

    /** Looks at the sound of 60 ms ago, when what came before and after it is both known. */
    private boolean look() {
        long c = count - hops(60);
        if (c < hops(120) || c < quietUntil) return pair();
        float p = at(c);
        boolean top = p >= floor && p >= loudest(c - hops(12), c) && p > loudest(c + 1, count - 1) * 0.999f;
        if (top) {
            float before = usual(c - hops(100), c - hops(12)), loudBefore = loudest(c - hops(80), c - hops(12)), after = usual(c + hops(32), c + hops(56));
            boolean sharp = p > jump * Math.max(before, 0.0008f) && loudBefore < p * 0.30f;
            boolean shortOne = after < p * 0.16f;
            if (sharp && shortOne && hollow(c) < HOLLOW) { why = "thin sound"; first = second = -1; quietUntil = c + hops(60); }
            else if (sharp && shortOne) {
                click(c, p);
                quietUntil = c + hops(60);
            } else if (p > floor * 2 && first >= 0 && second < 0 && c - first > hops(70)) { why = sharp ? "too long" : "not sudden"; first = -1; }
        }
        return pair();
    }

    private void click(long c, float p) {
        singles++;
        if (first < 0 || c - first > hops(GAP) || second >= 0) {
            if (second >= 0) why = "three clicks";
            boolean alone = second < 0 && loudest(c - hops(BEFORE), c - hops(14)) < p * 0.30f;      // nothing just before: not the end of a word
            first = alone ? c : -1; firstPeak = p;
            if (!alone) why = "sound just before";
            second = -1;
            return;
        }
        float gap = usual(first + hops(40), c - hops(14)), most = loudest(first + hops(48), c - hops(14));
        if (c - first < hops(110)) { why = "too close together"; first = -1; return; }
        if (p > firstPeak * 3.2f || p < firstPeak / 3.2f) { why = "one much louder"; first = c; firstPeak = p; return; }
        if (gap > Math.min(p, firstPeak) * 0.13f || most > Math.min(p, firstPeak) * 0.34f) { why = "sound between"; first = -1; return; }
        second = c; secondPeak = p;
    }

    /** Two clicks count once it has stayed quiet a moment longer, so words and tapping don't. */
    private boolean pair() {
        if (second < 0) return false;
        long since = count - second;
        if (since < hops(AFTER)) {
            if (since > hops(48) && at(count - 1) > Math.min(firstPeak, secondPeak) * 0.30f && count - 1 > second + hops(48)) { why = "sound just after"; first = second = -1; }
            return false;
        }
        first = second = -1;
        why = "";
        return true;
    }
}
