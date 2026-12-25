package com.talkpoint;

import java.util.Arrays;

/**
 * [feature: rests in silence] Notices that someone may be beginning to speak, so that the phone's recognizer only has to run then.
 *
 * It's allowed to be wrong in one direction only. A chair or a car may wake the recognizer for nothing, which is no worse than
 * letting it run all the time. A word said softly must never be missed. So it doesn't ask whether something sounds like a voice.
 * It learns how loud the room is and how much that wavers, for low, middle, high and hissing sounds separately, and whatever
 * stands out in any of them for about 60 thousandths of a second counts. A fan becomes part of the room after some seconds.
 * When it stops, the room counts as quiet again at once, so a soft voice is noticed right after it, too.
 *
 * Works on 16 kHz sound, 10 ms at a time, with a few dozen multiplications a sample. No Android classes, so it can be tested on a computer.
 */
final class VoiceStart {

    private static final int FRAME = 160;                   // 10 ms
    private static final int BANDS = 4;
    private static final float[][] BAND = {{458, 1.15f}, {1025, 1.28f}, {2190, 1.29f}, {4733, 1.25f}};       // middle in Hz, and how narrow
    private static final float NOTICED = 4.6f;              // how far something has to stand out, in units of how much the room wavers
    private static final float[] STEADY = {0.24f, 0.19f, 0.14f, 0.11f};          // even the steadiest noise wavers this much when it's measured for so short a time
    private static final float WILD = 0.35f;                // a restless room counts as no wilder than this, or a soft voice would have to shout over it
    private static final float LEAST = 0.00004f;            // quieter than this is no room at all
    private static final int SHORT = 5, LONG = 25, BLOCK = 50, BLOCKS = 7, SLOW = 200;       // frames
    private static final int LASTS = 6, HOLDS = 14, GAP = 5, PAUSE = 60;
    private static final int DEAD = 300;                    // frames of perfect silence: that's no room, that's a microphone that gives nothing

    // The filters: what's between two pitches gets through.
    private final float[] take = new float[BANDS], back1 = new float[BANDS], back2 = new float[BANDS], y1 = new float[BANDS], y2 = new float[BANDS];
    private float x1, u1, u2;
    private int filled;
    private boolean anything;
    private final float[] sum = new float[BANDS];

    // What was heard lately, for each band.
    private final float[][] shortly = new float[BANDS][SHORT], longer = new float[BANDS][LONG], quietest = new float[BANDS][BLOCKS];
    private final float[] quietNow = new float[BANDS], least = new float[BANDS];
    private final float[] room = new float[BANDS], wavers = new float[BANDS];        // loudness as a logarithm, and how much it wavers (squared)

    private long frames;
    private int dead;
    private float noticed = NOTICED;

    // Something that stands out.
    private long since = -1;                                // the frame it began with
    private int strong, quiet;
    private float top;
    private boolean told;
    private long began = -1, sounded = -1;                  // the first and the latest frame of the newest phrase that was reported

    VoiceStart() {
        for (int b = 0; b < BANDS; b++) {
            double w = 2 * Math.PI * BAND[b][0] / 16000, a = Math.sin(w) / (2 * BAND[b][1]);
            take[b] = (float) (a / (1 + a));
            back1[b] = (float) (-2 * Math.cos(w) / (1 + a));
            back2[b] = (float) ((1 - a) / (1 + a));
            Arrays.fill(quietest[b], Float.MAX_VALUE);
            quietNow[b] = Float.MAX_VALUE;
            // How much of an even hiss of that loudness gets through here.
            double e = 0, p1 = 0, p2 = 0, before = 0, before2 = 0;
            for (int i = 0; i < 2000; i++) {
                double u = i == 0 ? 1 : i == 1 ? -0.95 : 0, y = take[b] * (u - before2) - back1[b] * p1 - back2[b] * p2;
                before2 = before; before = u; p2 = p1; p1 = y;
                e += y * y;
            }
            least[b] = (float) (LEAST * LEAST * e);
        }
    }

    /** More willing by so many steps, after a word was missed. */
    void ease(int steps) { noticed = (float) (NOTICED * Math.pow(0.85, Math.max(0, steps))); }

    /** Takes in the next piece of sound. True in the moment someone may have begun to speak. */
    boolean feed(short[] in, int n) {
        boolean now = false;
        for (int i = 0; i < n; i++) {
            if (in[i] != 0) anything = true;
            float x = in[i] / 32768f, u = x - 0.95f * x1, d = u - u2;            // rooms rumble, so high sounds are lifted first
            x1 = x; u2 = u1; u1 = u;
            for (int b = 0; b < BANDS; b++) {
                float y = take[b] * d - back1[b] * y1[b] - back2[b] * y2[b];
                y2[b] = y1[b]; y1[b] = y;
                sum[b] += y * y;
            }
            if (++filled == FRAME) { filled = 0; now |= frame(); }
        }
        return now;
    }

    /** How many samples ago the newest phrase it reported began: what follows within half a second belongs to it. -1 when there was none. */
    long began() { return began < 0 ? -1 : (frames - began) * FRAME + filled; }

    /** How many samples ago that was still to be heard. -1 when there was none. */
    long sounded() { return sounded < 0 ? -1 : (frames - 1 - sounded) * FRAME + filled; }

    /** It has listened long enough to know the room. */
    boolean knows() { return frames >= 200; }

    /** The microphone has given nothing at all for three seconds, not even noise. */
    boolean dead() { return dead >= DEAD; }

    private boolean frame() {
        dead = anything ? 0 : dead + 1;
        anything = false;
        int s = (int) (frames % SHORT), l = (int) (frames % LONG), k = (int) (frames / BLOCK % BLOCKS);
        boolean blockOver = frames % BLOCK == BLOCK - 1;
        double out = 0;
        float raw = 0;
        for (int b = 0; b < BANDS; b++) {
            float e = sum[b] / FRAME;
            sum[b] = 0;
            shortly[b][s] = e;
            longer[b][l] = e;
            float lately = all(longer[b]) / LONG + least[b];                   // added up anew each time: after a shout, a running sum is off by more than a whole quiet room
            if (frames < LONG) continue;
            quietNow[b] = Math.min(quietNow[b], lately);
            float low = quietNow[b];
            for (float q : quietest[b]) low = Math.min(low, q);
            if (blockOver) { quietest[b][k] = quietNow[b]; quietNow[b] = Float.MAX_VALUE; }
            float loud = (float) Math.log(all(shortly[b]) / SHORT + least[b]);
            if (frames == LONG) { room[b] = (float) Math.log(lately); wavers[b] = 2 * STEADY[b] * STEADY[b]; }
            float w = Math.max(STEADY[b], Math.min(WILD, (float) Math.sqrt(wavers[b]))), by = loud - room[b];
            if (by > 0) out += by / w * (by / w);
            // The room is what's there most of the time. What stands out hardly teaches anything about it, or a soft word after a loud one would be missed.
            float c = Math.max(-2.5f * w, Math.min(2.5f * w, by));
            int slow = since >= 0 ? 8 * SLOW : SLOW;
            room[b] += c / slow;
            wavers[b] += (c * c * 1.15f - wavers[b]) / slow;
            float now = (float) Math.log(lately), never = (float) Math.log(low) + 0.15f;
            if (now < room[b] - 0.4f) room[b] += (now + 0.1f - room[b]) * 0.2f;              // much quieter all of a sudden: that's the room now
            if (never > room[b]) room[b] = never;                                            // it hasn't been quieter than this for four seconds
            raw += e / (float) Math.exp(room[b]);
        }
        frames++;
        if (frames < 2 * LONG) return false;                // half a second to get to know the room
        if (Math.sqrt(out) <= noticed) {
            if (since >= 0 && ++quiet > GAP) since = -1;
            return false;
        }
        quiet = 0;
        if (since < 0) { since = frames - 1; strong = 0; top = 0; told = false; }
        top = Math.max(top, raw);
        if (raw > 0.15f * top) strong++;                    // a knock is over at once, a word goes on
        if (told) { sounded = frames - 1; return false; }
        if (strong < LASTS && frames - since < HOLDS) return false;
        told = true;
        if (sounded < 0 || since - sounded > PAUSE) began = since;
        sounded = frames - 1;
        return true;
    }

    private static float all(float[] x) { float t = 0; for (float v : x) t += v; return t; }
}
