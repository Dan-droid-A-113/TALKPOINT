package com.talkpoint;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** The last few things that can be put back, newest first. Plain Java, so it can be tested on a computer. */
final class UndoStack {

    static final int MAX = 10;
    static final long SCREEN_MS = 2 * 60_000;

    private static final class Step {
        final String what;
        final Runnable how;       // null: this can't be undone
        final boolean screen;     // undone by going back, which only makes sense soon afterwards
        final long at;
        Step(String w, Runnable h, boolean s, long t) { what = w; how = h; screen = s; at = t; }
    }

    private final Deque<Step> steps = new ArrayDeque<>();

    void add(String what, Runnable how, long now) { push(new Step(what, how, false, now)); }

    /** Opening something. Only the newest one counts: going "back" for an older one would leave the wrong screen. */
    void addScreen(String what, Runnable back, long now) {
        steps.removeIf(s -> s.screen);
        push(new Step(what, back, true, now));
    }

    /** Something that is done for good, like a sent message, so "undo" says so instead of undoing the thing before it. */
    void addFinal(String what, long now) { push(new Step(what, null, false, now)); }

    private void push(Step s) {
        steps.push(s);
        while (steps.size() > MAX) steps.removeLast();
    }

    int size() { return steps.size(); }

    /** What "undo" would take back, if that was done in the last ms; else null. */
    String newest(long now, long ms) {
        Step s = steps.peek();
        return s == null || s.how == null || s.screen || now - s.at > ms ? null : s.what;
    }

    /** Undoes up to n things and says what happened. */
    String undo(int n, long now) {
        List<String> done = new ArrayList<>();
        while (done.size() < n && !steps.isEmpty()) {
            Step s = steps.peek();
            if (s.screen && now - s.at > SCREEN_MS) { steps.pop(); continue; }
            if (s.how == null) {
                if (!done.isEmpty()) break;            // stop in front of it, and say so next time
                steps.pop();
                return "I can't undo " + s.what + (steps.isEmpty() ? "" : ". Say “undo” again for the change before it");
            }
            steps.pop();
            try { s.how.run(); done.add(s.what); }
            catch (RuntimeException e) { return (done.isEmpty() ? "" : "Undid " + join(done) + ". ") + "Couldn't undo " + s.what; }
        }
        return done.isEmpty() ? "Nothing to undo" : "Undid " + join(done);
    }

    private static String join(List<String> l) {
        if (l.size() == 1) return l.get(0);
        return String.join(", ", l.subList(0, l.size() - 1)) + " and " + l.get(l.size() - 1);
    }
}
