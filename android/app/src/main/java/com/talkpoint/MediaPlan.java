package com.talkpoint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Which microphone to listen with while the phone itself makes sound: a reel, a video, music. The one of a phone call takes out what the phone's
 * own speaker plays, so the lyrics aren't taken for commands. How much it takes out is measured the first times. On a phone where it doesn't help,
 * only words after "Talkpoint" count until it's quiet again. Plain Java, so it can be tested. [feature: media filter]
 */
final class MediaPlan {

    enum Mic { PLAIN, CALL }

    static final long STAY = 3500;                 // between two reels it doesn't go back and forth
    static final long AGAIN = 10 * 60_000L;        // it couldn't be opened, or gave nothing: so long until the next try
    static final int ENOUGH = 3, KEPT = 7;         // so often it's measured before it's believed
    static final double HELPS = 6;                 // decibels that it has to take out

    private final List<Double> drops = new ArrayList<>();
    private boolean plays;
    private long quietSince = Long.MIN_VALUE / 2, failedAt = Long.MIN_VALUE / 2;

    /** Whether something is coming out of the phone's own speaker now. */
    void plays(boolean on, long now) { if (plays && !on) quietSince = now; plays = on; }
    boolean plays() { return plays; }

    /** It plays, or did so a moment ago. */
    boolean sounds(long now) { return plays || now - quietSince < STAY; }

    /** free: Talkpoint has the microphone for itself, there's no call and no other app that records. */
    Mic mic(long now, boolean free) { return free && sounds(now) && works(now) ? Mic.CALL : Mic.PLAIN; }

    /** What plays can't be taken out, so words only count after its name. */
    boolean nameOnly(long now, boolean free) { return sounds(now) && mic(now, free) == Mic.PLAIN; }

    /** In how many milliseconds the answer may be another one without anything happening. -1: not at all. */
    long next(long now) { return plays || now - quietSince >= STAY ? -1 : quietSince + STAY - now + 20; }

    void failed(long now) { failedAt = now; }

    private boolean works(long now) { return now - failedAt >= AGAIN && !useless(); }

    /** It still has to be found out how much it takes out here. */
    boolean unsure() { return drops.size() < ENOUGH; }

    private boolean useless() { return !unsure() && median() < HELPS; }

    /** What it takes out, in decibels. */
    double median() {
        if (drops.isEmpty()) return 0;
        List<Double> s = new ArrayList<>(drops);
        Collections.sort(s);
        return s.size() % 2 == 1 ? s.get(s.size() / 2) : (s.get(s.size() / 2 - 1) + s.get(s.size() / 2)) / 2;
    }

    /**
     * How loud (in decibels, below 0) the room was before it played, what played with the plain microphone, and the same with the other one. False when
     * that says nothing, because it was hardly louder than the room.
     */
    boolean measured(double room, double plain, double call) {
        if (plain < -58 || plain - room < 9) return false;
        drops.add(Math.max(-20, Math.min(60, plain - call)));
        if (drops.size() > KEPT) drops.remove(0);
        return true;
    }

    /**
     * One touch stops a reel, and another one lets it go on. What to say after such a touch, or null when it takes one more, because it had been
     * stopped already and that touch let it go on. before, now: whether the phone makes a sound, before the touch and a moment after it.
     */
    static String touched(boolean stop, boolean before, boolean now) {
        if (!stop) return "Playing";
        return !now ? "Paused" : before ? "It goes on. Say “mute”" : null;
    }

    /** All that was measured, to be kept: "21.5 18.0". */
    String kept() {
        StringBuilder b = new StringBuilder();
        for (double d : drops) b.append(b.length() == 0 ? "" : " ").append(String.format(Locale.ROOT, "%.1f", d));
        return b.toString();
    }

    void known(String kept) {
        drops.clear();
        for (String s : kept.trim().split(" ")) try { if (!s.isEmpty()) drops.add(Double.parseDouble(s)); } catch (NumberFormatException ignored) {}
        while (drops.size() > KEPT) drops.remove(0);
    }

    /** Switched off and on again by hand: everything is found out anew. */
    void forget() { drops.clear(); failedAt = Long.MIN_VALUE / 2; }

    String state(long now, boolean free) {
        return (plays ? "playing" : sounds(now) ? "just played" : "quiet") + ", " + (nameOnly(now, free) ? "only after its name" : mic(now, free) == Mic.CALL ? "call microphone" : "plain microphone")
                + ", takes out " + (drops.isEmpty() ? "unknown" : Math.round(median()) + " dB of " + drops.size()) + (now - failedAt < AGAIN ? ", failed lately" : "");
    }
}
