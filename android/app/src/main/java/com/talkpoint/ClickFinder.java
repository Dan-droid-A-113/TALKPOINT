package com.talkpoint;

import java.util.List;

/**
 * Finds tongue clicks: one alone, which ends typing, and two in a row, which clear the text box. Plain Java, so it can be tested
 * with recordings.
 *
 * A tongue click is a sharp knock: it starts out of near silence, is far louder than what was there before, and nearly all of it
 * is over within a hundredth of a second. The end of a word is never like that. Other knocks can be, so a click has to stand in
 * silence, and it can be taught: then only what sounds like that person's own click counts.
 *
 * All limits here were set by measuring 360 real clicks by 47 people, 18 minutes of speech and an hour of everyday noises.
 * [feature: keep typing]
 */
final class ClickFinder {

    static final int RATE = 16000;
    private static final int HOP = 64;                                   // 4 ms
    private static final float MS = 1000f * HOP / RATE;
    private static final int KEEP = 512;                                 // about 2 seconds
    static final float GAP = 500, BEFORE = 700, AFTER = 550;             // two in a row, in milliseconds
    static final float QUIET = 0.20f, ALONE_BEFORE = 260, ALONE_AFTER = 460;

    private final float jump, floor;
    private final boolean pairs, ones;                                   // which of the two is wanted
    private final Click like;                                            // what this person's click sounds like, or null

    private final float[] level = new float[KEEP];                       // how loud each 4 ms was, without low rumble
    private final float[] wave = new float[RATE / 4];                    // the last quarter of a second, as it was
    private final float[] talk = new float[60];                          // the loudest moment of each tenth of a second, for six seconds
    private long count, samples;                                         // 4 ms pieces and samples so far
    private float last, last2, peak;
    private int filled;
    private long first = -1, second = -1, solo = -1;                     // where the two clicks were, and one alone
    private float firstPeak, secondPeak, soloPeak;
    private long quietUntil;
    private boolean soloHit, knocked;
    private Click lastClick;
    int singles;                                                         // for the try-it screen
    String why = "";                                                     // what broke the last one, for tuning

    /** Two in a row. ease: 0 ordinary, 1 for softer clicks. */
    ClickFinder(int ease) { this(ease, true, false, null); }

    /** pairs: two in a row are noticed. ones: one alone is as well. own: only clicks like that one count, or null for any. */
    ClickFinder(int ease, boolean pairs, boolean ones, Click own) {
        jump = ease <= 0 ? 12 : 10;
        floor = ease <= 0 ? 0.024f : 0.016f;
        this.pairs = pairs; this.ones = ones; like = own;
    }

    /** True once after a click that stood alone. */
    boolean one() { boolean b = soloHit; soloHit = false; return b; }

    /** True once when a click has begun that may turn out to stand alone. */
    boolean knock() { boolean b = knocked; knocked = false; return b; }

    /** The sound of the newest click, for learning it. */
    Click newest() { return lastClick; }

    /** What a click sounds like: how its sound lies between low and high, how quickly it's over, and how much of a hiss is in it. */
    static final class Click {
        static final int BANDS = 10, ALL = BANDS + 6;
        final float[] at = new float[ALL];
        int of = 1;                                                      // so many clicks went into it
        float room = 0.28f;                                              // how far another one may be from it

        float far(Click o) { double d = 0; for (int i = 0; i < ALL; i++) d += (at[i] - o.at[i]) * (at[i] - o.at[i]); return (float) Math.sqrt(d); }

        /** The middle of several clicks by the same person. The one that's furthest from it says how much room there has to be. */
        static Click of(List<Click> all) {
            Click m = new Click();
            for (Click c : all) for (int i = 0; i < ALL; i++) m.at[i] += c.at[i] / all.size();
            m.of = all.size();
            float most = 0;
            for (Click c : all) most = Math.max(most, m.far(c));
            m.room = Math.max(0.18f, Math.min(0.34f, most * 1.5f + 0.03f));
            return m;
        }

        @Override public String toString() {
            StringBuilder b = new StringBuilder(of + ";" + room);
            for (float v : at) b.append(';').append(v);
            return b.toString();
        }

        /** What toString made, or null. */
        static Click from(String s) {
            try {
                String[] p = s.split(";");
                if (p.length != ALL + 2) return null;
                Click c = new Click();
                c.of = Integer.parseInt(p[0]); c.room = Float.parseFloat(p[1]);
                for (int i = 0; i < ALL; i++) c.at[i] = Float.parseFloat(p[i + 2]);
                return c;
            } catch (RuntimeException e) { return null; }
        }
    }

    // ------------------------------------------------------------------ the sound of one knock

    private static final int WINDOW = 512, LEAD = 96;                    // 32 ms, 6 of them before its loudest moment
    private static final int[] EDGES = {0, 250, 500, 800, 1200, 1800, 2600, 3500, 4600, 6000, 8001};

    private float wave(long i) { return i < 0 || i >= samples || i < samples - wave.length ? 0 : wave[(int) (i % wave.length)]; }

    /** The sound of the knock in that piece of 4 ms. Null when it isn't over quickly enough for a tongue click. */
    private Click sound(long c, float p) {
        long top = c * HOP;
        float most = 0;
        for (long i = c * HOP; i < (c + 1) * HOP; i++) { float h = Math.abs(wave(i) - 1.6f * wave(i - 1) + 0.64f * wave(i - 2)); if (h > most) { most = h; top = i; } }
        long from = top - LEAD;
        double[] re = new double[WINDOW], im = new double[WINDOW];
        double all = 1e-12, e2 = 0, e5 = 0, e10 = 0, near = 1e-12, late = 0;
        for (int i = 0; i < WINDOW; i++) {
            double v = i == 0 ? wave(from) : wave(from + i) - 0.6 * wave(from + i - 1), e = v * v;
            all += e;
            if (i <= LEAD + 32) e2 += e;
            if (i <= LEAD + 80) e5 += e;
            if (i <= LEAD + 160) e10 += e;
            re[i] = v * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (WINDOW - 1)));
        }
        for (long i = top - LEAD + 1; i < top + 320; i++) { double d = wave(i) - wave(i - 1); near += d * d; }
        for (long i = top + 321; i < top + 800; i++) { double d = wave(i) - wave(i - 1); late += d * d; }
        float d8 = after(c, 2) / p, d16 = after(c, 4) / p, d24 = after(c, 6) / p;
        if (e10 < 0.70 * all || late > 0.06 * near || d16 > 0.36f || d24 > 0.20f) { why = "not over quickly"; return null; }
        if (e2 > 0.997 * all) { why = "a jump in the sound, not a sound"; return null; }          // the microphone switching, not a mouth
        fft(re, im);
        double sum = 1e-12, plain = 0, logs = 0;
        double[] b = new double[Click.BANDS];
        for (int k = 0, band = 0; k <= WINDOW / 2; k++) {
            double hz = k * (double) RATE / WINDOW, v = Math.sqrt(re[k] * re[k] + im[k] * im[k]);
            while (hz >= EDGES[band + 1]) band++;
            b[band] += v; sum += v;
            if (k >= 8 && k < 250) { plain += v; logs += Math.log(v + 1e-9); }
        }
        Click k = new Click();
        for (int j = 0; j < Click.BANDS; j++) k.at[j] = (float) Math.sqrt(b[j] / sum);
        float[] more = {(float) (0.35 * e2 / all), (float) (0.35 * e5 / all), 0.5f * (float) Math.sqrt(d8), 0.5f * (float) Math.sqrt(d16), 0.4f * (float) Math.sqrt(d24),
                0.25f * (float) Math.min(1, Math.exp(logs / 242) / (plain / 242 + 1e-9))};
        System.arraycopy(more, 0, k.at, Click.BANDS, more.length);
        return k;
    }

    private float after(long c, int hops) { return Math.max(at(c + hops), at(c + hops + 1)); }

    private static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) { double t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double a = -2 * Math.PI / len, wr = Math.cos(a), wi = Math.sin(a);
            for (int i = 0; i < n; i += len) {
                double cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int p = i + k, q = p + len / 2;
                    double xr = re[q] * cr - im[q] * ci, xi = re[q] * ci + im[q] * cr;
                    re[q] = re[p] - xr; im[q] = im[p] - xi; re[p] += xr; im[p] += xi;
                    double t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t;
                }
            }
        }
    }

    // ------------------------------------------------------------------ listening

    private float at(long i) { return i < 0 || i <= count - KEEP ? 0 : level[(int) (i % KEEP)]; }
    private float loudest(long from, long to) { float m = 0; for (long i = from; i < to; i++) m = Math.max(m, at(i)); return m; }
    private float usual(long from, long to) { float s = 0; int k = 0; for (long i = from; i < to; i++) { s += at(i); k++; } return k == 0 ? 0 : s / k; }
    private static long hops(float ms) { return Math.round(ms / MS); }

    /** How loud this person speaks here. The very loudest moments are left out, they may be clicks themselves. */
    private float speech() {
        float a = 0, b = 0, c = 0, d = 0;
        for (float v : talk) if (v > a) { d = c; c = b; b = a; a = v; } else if (v > b) { d = c; c = b; b = v; } else if (v > c) { d = c; c = v; } else if (v > d) d = v;
        return d;
    }

    /** Takes the next bit of sound. True when it completed two clicks. */
    boolean feed(short[] b, int n) {
        boolean hit = false;
        for (int i = 0; i < n; i++) {
            float x = b[i] / 32768f, h = x - 1.6f * last + 0.64f * last2;     // takes away the low rumble of voices and fans
            wave[(int) (samples++ % wave.length)] = x;
            last2 = last; last = x;
            peak = Math.max(peak, Math.abs(h));
            if (++filled < HOP) continue;
            level[(int) (count % KEEP)] = peak;
            int t = (int) (count / 25 % talk.length);
            talk[t] = count % 25 == 0 ? peak : Math.max(talk[t], peak);
            count++;
            filled = 0; peak = 0;
            hit |= look();
            alone();
        }
        return hit;
    }

    /** Looks at the sound of 60 ms ago, when what came before and after it is both known. */
    private boolean look() {
        long c = count - hops(60);
        if (c < hops(120) || c < quietUntil) return pair();
        float p = at(c);
        boolean top = p >= floor && p >= loudest(c - hops(12), c) && p > loudest(c + 1, count - 1) * 0.999f;
        if (top) {
            float before = usual(c - hops(100), c - hops(12)), loudBefore = loudest(c - hops(80), c - hops(12)), after = usual(c + hops(32), c + hops(56));
            boolean sharp = p > jump * Math.max(before, 0.0008f) && loudBefore < p * 0.30f, over = after < p * 0.16f;
            if (sharp && over) {
                quietUntil = c + hops(60);
                Click k = p < 0.4f * speech() ? null : sound(c, p);
                if (k == null) { if (first >= 0 && second < 0) first = -1; }
                else if (like != null && like.far(k) > like.room) why = "another kind of click";
                else click(c, p, k);
            } else if (p > floor * 2 && first >= 0 && second < 0 && c - first > hops(70)) { why = sharp ? "too long" : "not sudden"; first = -1; }
        }
        return pair();
    }

    private void click(long c, float p, Click k) {
        lastClick = k;
        singles++;
        if (ones) {
            boolean another = solo >= 0 && c - solo < hops(GAP);             // the second of two: the first one still stands for both
            if (!another && loudest(c - hops(ALONE_BEFORE), c - hops(14)) < p * QUIET) { solo = c; soloPeak = p; knocked = true; }
            else if (!another) why = "sound just before";
        }
        if (!pairs) return;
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
        solo = -1;                                                         // two in a row mean something else
    }

    /** A click that stands alone counts once it has stayed quiet for a while after it. */
    private void alone() {
        if (solo < 0) return;
        long since = count - solo;
        if (since > hops(44) && at(count - 1) > soloPeak * QUIET && !(first == solo && since < hops(GAP + 60) && count - quietUntil < 0)) {
            // It may be the second of two. That's known 60 ms later, so one that is wanted in pairs too waits for that.
            if (pairs && since < hops(GAP) && !waiting) { waiting = true; waitUntil = count + hops(72); }
            else if (!waiting) { why = "sound just after"; solo = -1; return; }
        }
        if (waiting) { if (count < waitUntil) return; waiting = false; if (solo >= 0 && second < 0) { why = "sound just after"; solo = -1; } return; }
        if (since < hops(ALONE_AFTER)) return;
        solo = -1;
        soloHit = true;
        why = "";
    }

    private boolean waiting;
    private long waitUntil;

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
