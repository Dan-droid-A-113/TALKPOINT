package com.talkpoint;

/**
 * [feature: own microphone] Turns quiet speech up before it's recognized, so nobody has to shout.
 *
 * The phone's recognizer gives up on quiet speech: of 192 commands said softly it heard nothing at all in half, and in
 * almost none once the same sound was turned up. The amount follows the voice: it's set anew after every phrase, goes down
 * at once when someone gets loud, and never so far that the room's own noise becomes loud. Peaks are rounded off, not cut.
 * When a phrase turns out to have been much too quiet, it says so, and the same words can be listened to once more, louder.
 *
 * Works on 16 kHz sound, 10 ms at a time. No Android classes, so it can be tested on a computer.
 */
final class Louder {

    private static final int FRAME = 160;                   // 10 ms
    private static final double TARGET = 0.085;             // how loud speech should be: about -21 dB of full scale
    private static final double MOST = 40;                  // never more than this many times louder
    private static final double NOISE_LIMIT = 0.010;        // the room's own noise is never turned up past this
    private static final double CLEARLY = 2.2;              // speech is at least this many times louder than the room

    private double most = MOST;                             // [feature: media filter] less with the microphone of a call, or what's left of a song is turned up again
    private double floor = 0.0008;                          // the room when nobody speaks
    private double voice;                                   // the latest voice, 0 until one was heard
    private double gain = 6;                                // before anything was heard: a careful guess
    private double low = 1, lowBefore = 1;                  // quietest moments of this second and the one before
    private int frames, voiced, sinceVoice;
    private final double[] smooth = new double[3];

    private static final int PAUSE = 45, WORD = 20;         // frames: so long a pause ends a phrase, so much voice makes one
    private boolean talking;
    private int phrase, phraseVoice, gap;                   // frames since it began, those with a voice in them, quiet ones since the last of those
    private double phraseLoud, phraseGain;
    private int tooQuiet;                                   // how many frames ago a phrase began that wasn't turned up nearly enough. 0: there's none
    private double needed = 1;

    double gain() { return gain; }

    /** Never more than so many times louder. [feature: media filter] */
    Louder atMost(double times) { most = Math.min(MOST, times); gain = Math.min(gain, most); return this; }

    /** How many samples ago a phrase began that was much too quiet, or 0. It's told only once. */
    int tooQuiet() { int x = tooQuiet; tooQuiet = 0; return x * FRAME; }

    /** How much louder that phrase should have been. */
    double needed() { return needed; }

    static short louder(short x, double times) { return (short) Math.round(round(x / 32768.0 * times) * 32767); }

    /** The same sound, turned up. in and out may be the same array. */
    void turnUp(short[] in, int n, short[] out) {
        for (int at = 0; at < n; at += FRAME) {
            int len = Math.min(FRAME, n - at);
            double sum = 0, peak = 0;
            for (int i = 0; i < len; i++) { double x = in[at + i] / 32768.0; sum += x * x; peak = Math.max(peak, Math.abs(x)); }
            double before = gain, want = follow(Math.sqrt(sum / len), peak);
            // Down within this very piece of sound, up gently, so that a word doesn't swell while it's being said.
            gain = want < before ? want : before + (want - before) * 0.12;
            for (int i = 0; i < len; i++) {
                double g = before + (gain - before) * (i + 1) / len;
                out[at + i] = (short) Math.round(round(in[at + i] / 32768.0 * g) * 32767);
            }
        }
    }

    /** Takes in how loud this moment was and says how much louder it should be. */
    private double follow(double rms, double peak) {
        smooth[frames % 3] = rms;
        double now = frames < 2 ? rms : (smooth[0] + smooth[1] + smooth[2]) / 3;
        low = Math.min(low, now);
        if (++frames % 100 == 0) { lowBefore = low; low = 1; }          // every second
        double quiet = Math.max(1e-5, Math.min(low, lowBefore));
        floor += (quiet - floor) * (quiet < floor ? 0.2 : 0.01);
        boolean speaks = now > floor * CLEARLY && now > 0.0004;
        if (tooQuiet > 0) tooQuiet++;
        if (speaks && !talking) { talking = true; phrase = phraseVoice = 0; phraseLoud = phraseGain = 0; }
        if (talking) {
            phrase++;
            if (speaks) { gap = 0; phraseVoice++; phraseLoud = Math.max(phraseLoud, now); phraseGain = Math.max(phraseGain, gain); }
            else if (++gap > PAUSE) { talking = false; phraseOver(); }
        }
        if (speaks) {
            voiced++; sinceVoice = 0;
            // The loud parts of the words count, not the gaps between them.
            if (voice == 0 || now > voice) voice += (now - voice) * (voice == 0 ? 1 : 0.35);
            else voice += (now - voice) * 0.004;
        } else {
            voiced = 0;
            if (++sinceVoice > 3000 && voice > 0) voice += (0.006 - voice) * 0.002;   // half a minute of nothing: slowly forget who spoke
        }
        double want = voice == 0 ? 6 : TARGET / voice;
        want = Math.min(want, NOISE_LIMIT / floor);
        if (peak > 0) want = Math.min(want, 1.6 / peak);
        return Math.max(1, Math.min(most, want));
    }

    /** The words that come next are most likely said the way these were. */
    private void phraseOver() {
        if (phraseVoice < WORD) return;                     // a knock or a click
        double loud = phraseLoud * 0.9;
        if (loud < voice) voice *= Math.pow(loud / voice, 0.85);
        double times = Math.max(1, Math.min(most, Math.min(TARGET / loud, NOISE_LIMIT / floor)));
        if (times > phraseGain * 1.8) { tooQuiet = phrase; needed = times; }
    }

    /** Straight up to about 0.7, then bending, so that loud peaks stay below the limit without being cut flat. */
    private static double round(double x) {
        double a = Math.abs(x);
        if (a <= 0.7) return x;
        return Math.signum(x) * (0.7 + 0.29 * Math.tanh((a - 0.7) / 0.29));
    }
}
