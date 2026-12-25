package com.talkpoint;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/** How long each part of the last commands took. Kept in memory only. Plain Java. */
final class Speed {

    static final String PREF_SHOW = "show_speed";
    private static final int KEEP = 50;

    /** One command. Times in ms; -1 when that part wasn't needed. */
    static final class Run {
        long waited = -1;           // from the last new word until Talkpoint acted
        double understood = -1;     // rules only
        long voice = -1, ai = -1;   // voice lock, AI
        long ear = -1;              // the second listener [feature: second listener]
        long carriedOut = -1;       // until its first step was done
        String route = "rule";

        long total() { return Math.max(0, waited) + Math.max(0, voice) + Math.max(0, ear) + Math.max(0, ai) + Math.max(0, carriedOut); }

        @Override public String toString() {
            StringBuilder b = new StringBuilder();
            if (waited >= 0) b.append("waited ").append(waited).append(" ms");
            if (voice >= 0) b.append(b.length() > 0 ? ", " : "").append("voice ").append(voice).append(" ms");
            if (understood >= 0) b.append(b.length() > 0 ? ", " : "").append("rules ").append(String.format(Locale.ROOT, "%.1f", understood)).append(" ms");
            if (ear >= 0) b.append(b.length() > 0 ? ", " : "").append("heard twice ").append(ear).append(" ms");       // [feature: second listener]
            if (ai >= 0) b.append(b.length() > 0 ? ", " : "").append("AI ").append(ai).append(" ms");
            if (carriedOut >= 0) b.append(b.length() > 0 ? ", " : "").append("done in ").append(carriedOut).append(" ms");
            return b.toString();
        }
    }

    private static final Deque<Run> runs = new ArrayDeque<>();

    private Speed() {}

    static synchronized void add(Run r) { runs.addFirst(r); while (runs.size() > KEEP) runs.removeLast(); }
    static synchronized Run last() { return runs.peekFirst(); }
    static synchronized int count() { return runs.size(); }

    interface Part { double of(Run r); }

    /** The middle and the slow end (9 out of 10 are faster) of one part, or null when it never happened. */
    static synchronized double[] middle(Part p) {
        List<Double> v = new ArrayList<>();
        for (Run r : runs) if (p.of(r) >= 0) v.add(p.of(r));
        if (v.isEmpty()) return null;
        Collections.sort(v);
        return new double[] {v.get(v.size() / 2), v.get(Math.min(v.size() - 1, v.size() * 9 / 10)), v.size()};
    }
}
