package com.talkpoint;

import java.util.Locale;

/**
 * [feature: rests in silence] Decides when the phone's recognizer may rest because nobody speaks, and when it has to listen again.
 *
 * It rests only after a round in which nothing was said. It listens again when VoiceStart notices something, from a little
 * before that began; when words are expected; and every now and then all the same, to see whether something was missed.
 * If the recognizer ever understands words that VoiceStart hadn't noticed, there's no more resting for ten minutes,
 * and after the third time none until Talkpoint starts again. Rather a warm phone than a deaf one.
 *
 * Not the rest of a class, an exam or a pause: there the microphone is off. Here it stays on, only the recognizer has nothing to do.
 * No Android classes and no clock of its own, so days of it can be tested in seconds on a computer. Times are uptimeMillis.
 */
final class Stillness {

    static final int BEFORE = 600;                          // listening starts this long before the first sound that stood out: soft beginnings ("s", "f") come up to a third of a second earlier
    static final int PAUSE = 300;                           // between two rounds: started again too fast, Google's recognizer says it's busy
    private static final long FIRST = 20_000, MOST = 120_000, SULK = 600_000, REPORT = 600_000;
    private static final int ENOUGH = 3;

    boolean on;                                             // nobody speaks, so no round is open
    private boolean ended;                                  // the next round is the first one after a rest
    private long since;                                     // when that began
    private long next;                                      // the next round begins with what was said from here on, 0: as usual
    private boolean looks;                                  // the next round only looks in
    private long every = FIRST;                             // how long it rests before it looks in
    private long notBefore;                                 // not trusted until then
    private int missed;

    // The round that's open.
    boolean looksIn;                                        // it only looks whether something was missed
    long woken;                                             // it was started by a voice, and hears from here on. 0: it wasn't
    private boolean twice;                                  // it's the second try with these words
    private long from;                                      // it hears what was said from here on
    private boolean asked;                                  // its first words were compared

    // For the log and for Controls.
    private long rested, listened, restedNow, listenedNow, reported;
    private int wokenNow, wordsNow, looksNow;
    private long slowAwake, slowRested;
    private int awake, restedWords;

    /** A round is over and nobody said anything. True when it may rest now. may: nothing else speaks against it. voice: something stood out since. */
    boolean begin(long now, boolean may, boolean voice) {
        if (looksIn) { every = Math.min(MOST, every + every / 6); looksIn = false; }       // nothing was missed
        if (!may || voice || missed >= ENOUGH || now < notBefore) return false;
        on = true;
        since = now;
        next = 0;
        looks = false;
        if (reported == 0) reported = now;
        return true;
    }

    /** Something stood out that began then. How long to wait with the next round, or -1 when it isn't resting. */
    long voice(long now, long began) {
        if (!on) return -1;
        next = began < since - 1000 ? 0 : began - BEFORE;   // nothing new: then it's the microphone, which gives nothing at all any more
        twice = false;
        wokenNow++;
        return Math.max(0, PAUSE - (now - since));
    }

    /** Asked every second while it rests. True when it's time to listen again, although nothing stood out. */
    boolean look(long now, boolean may) {
        if (!on) return false;
        if (!may) return true;                              // words are expected now, or the microphone went off
        if (now - since < every) return false;
        looks = true;
        looksNow++;
        return true;
    }

    /** Listening goes on, or the microphone went off. */
    void end(long now) {
        if (!on) return;
        on = false;
        ended = true;
        rested += now - since;
        restedNow += now - since;
    }

    /** A round starts now and would hear everything from "usual" on. Up to "done", everything was dealt with. Returns from when on it should hear. */
    long round(long now, long usual, long done) {
        looksIn = looks;
        woken = next > now - 6000 ? Math.max(done, next) : 0;
        // Called with the button for example. Nobody spoke during the rest, so there's nothing to catch up with.
        from = woken > 0 ? woken : ended && !looksIn ? Math.max(usual, now - BEFORE) : usual;
        ended = false;
        next = 0;
        looks = false;
        asked = false;
        return from;
    }

    /** That round is over. */
    void over(long ms) { listened += Math.max(0, ms); listenedNow += Math.max(0, ms); }

    /** The round a voice had started failed before a single word. Returns from when on the same words can be heard once more, 0 when not: only once, and not after they're gone. */
    long again(long now) {
        if (woken <= 0 || twice || now - woken > 5000) return 0;
        twice = true;
        next = woken;
        return next;
    }

    /** The moment from which on something must have stood out when there are words in this round. A little earlier than what the recognizer got. */
    long from() { return from - 300; }

    /**
     * The first words of a round. noticed: something had stood out by then. began: when. Returns 1 when that was a miss, 0 when all is
     * well, -1 when these words don't count: a stray sound can become "a" or "En", and a round is only looked at once.
     */
    int words(String heard, boolean noticed, long began, long now) {
        if (asked) return -1;
        int letters = 0;
        for (int i = 0; i < heard.length(); i++) if (Character.isLetterOrDigit(heard.charAt(i))) letters++;
        if (letters < 3) return -1;
        asked = true;
        if (noticed) {
            every = Math.min(MOST, every + every / 2);
            if (woken > 0) wordsNow++;
            long slow = now - began;
            if (began > 0 && slow > 0 && slow < 6000) { if (woken > 0) { slowRested += slow; restedWords++; } else { slowAwake += slow; awake++; } }
            return 0;
        }
        missed++;
        every = FIRST;
        notBefore = now + SULK;
        return 1;
    }

    /** How often a voice was missed. */
    int missed() { return missed; }

    /** Until when it doesn't rest, for the log. */
    String state() { return missed >= ENOUGH ? "no more resting until Talkpoint starts again" : "no resting for ten minutes, and more willing from now on"; }

    /** Every ten minutes a line for the log, otherwise null. */
    String report(long now) {
        if (reported == 0 || now - reported < REPORT) return null;
        String s = "rests in silence: " + percent(restedNow, listenedNow) + "% of the last " + (now - reported) / 60_000 + " minutes, woken " + wokenNow + " times, " + wordsNow + " of them for words, looked in " + looksNow
                + " times, now after " + every / 1000 + " s, missed " + missed + " since the start" + speed();
        reported = now;
        restedNow = listenedNow = 0;
        wokenNow = wordsNow = looksNow = 0;
        return s;
    }

    /** How long after a voice began the first words were there. That tells whether resting makes anything slower. */
    private String speed() {
        String a = awake == 0 ? "" : String.format(Locale.ROOT, "%d ms while it listened (%d)", slowAwake / awake, awake), r = restedWords == 0 ? "" : String.format(Locale.ROOT, "%d ms out of a rest (%d)", slowRested / restedWords, restedWords);
        return a.isEmpty() && r.isEmpty() ? "" : "; first words " + a + (a.isEmpty() || r.isEmpty() ? "" : ", ") + r + " after the voice began";
    }

    private static long percent(long part, long rest) { return part + rest == 0 ? 0 : Math.round(100.0 * part / (part + rest)); }

    /** For Controls, "" while there's nothing to tell. */
    String tell() {
        if (missed >= ENOUGH) return "The recognizer no longer rests while nobody speaks, because a voice was missed that way.";
        return rested < 60_000 ? "" : "The recognizer could rest " + percent(rested, listened) + "% of the time, because nobody spoke.";
    }
}
