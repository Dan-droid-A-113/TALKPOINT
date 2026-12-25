package com.talkpoint;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * [feature: record action] The pages somebody came through while they were being recorded. Some phones, OnePlus among them, keep the
 * swipe from the edge to themselves: nobody hears of it, neither the window that sees the touches nor the apps. What shows it is an
 * earlier page being there again, without anything having been touched. Seen on a CPH2569 on 25 December: "back" was missing in the
 * recording, and everything after it was done on the wrong page.
 *
 * How often they swiped can't be told from that, and it may be different another day. So what's remembered is which page it led to,
 * and when it's done again, it goes back until that one is there. Plain Java, so it can be tested on a computer.
 */
final class Trail {

    private static final int MOST = 30;
    private static final long OWES = 5000;                  // so long after a touch, the next page may still be its doing
    private static final double SAME = 0.6;                 // so much of what's written there is the same: the same page, scrolled a little or with something new
    private static final double SOME = 0.33;                // the same page at another place, when nothing at all is left of the one before

    private final List<Scene> way = new ArrayList<>();      // where they came from, the first page first
    private Scene here;
    private long at, settled;                               // when it was last looked at, and the touch that has already led somewhere
    private boolean away;                                   // on the home screen, or on the way to another app
    private long gone;                                      // since when
    private String marks = "";
    private int far;

    void clear() { way.clear(); here = null; marks = ""; away = false; }

    /** The home screen is in front, or an app is being opened, which comes up where it was left. */
    void left(long time) { away = true; gone = time; }

    /** What's on the screen now. touched: when something was last done that can lead to another page. True when they went back to an earlier one. */
    boolean seen(Scene now, long time, long touched) {
        if (now.front.isEmpty()) return false;
        // Opening an app leads to one page, and to nothing after it.
        boolean theirs = away ? touched > gone : touched >= at || touched > settled && time - touched < OWES, back = false;
        if (away) settled = Math.max(settled, touched);
        boolean came = away;
        away = false;
        double like = here == null ? 1 : like(here, now), best = 0;
        if (like >= SAME) { here = now; at = time; return false; }
        int k = -1;
        for (int i = way.size() - 1; i >= 0 && best < SAME; i--) { double l = like(way.get(i), now); if (l > best) { best = l; k = i; } }
        if (best < (theirs ? SAME : Math.max(SOME, 2 * like))) k = -1;
        if (k >= 0) {
            Scene to = way.get(k), last = here;
            far = 0;
            for (int i = way.size(); i > k; i--) { Scene s = i == way.size() ? here : way.get(i); if (s.front.equals(now.front)) { if (far == 0) last = s; far++; } }
            // Another app that was open before comes up where it was left, and nobody swiped back to that.
            boolean stayed = came && !here.front.equals(now.front) && far <= 1;
            if (!theirs && !stayed) { back = true; marks = own(to, last); }
            else marks = "";
            while (way.size() > k) way.remove(way.size() - 1);
        } else if (theirs || came) {
            way.add(here);
            if (way.size() > MOST) way.remove(0);
        }                                                   // otherwise it's the same page, only now with something on it
        if (theirs) settled = Math.max(settled, touched);
        here = now;
        at = time;
        return back;
    }

    /** What tells the page they went back to from the one they left. */
    String marks() { return marks; }

    /** At most so many pages lay between the two. */
    int far() { return Math.max(1, Math.min(6, far)); }

    private static double like(Scene a, Scene b) { return a.front.equals(b.front) ? Math.min(a.still(b), b.still(a)) : 0; }

    /** The app's own names for things ("#" in front), which stay the same from day to day, and a few of the words. */
    private static Set<String> all(Scene c) {
        Set<String> s = new LinkedHashSet<>();
        for (Scene.Thing t : c.all) if (!t.id.isEmpty() && t.app.equals(c.front)) s.add("#" + t.id);
        for (Scene.Thing t : c.all) if (!t.box && t.app.equals(c.front) && t.label().length() >= 3 && t.label().length() <= 40 && !t.label().contains("\n")) s.add(t.label());
        return s;
    }

    private static String own(Scene to, Scene from) {
        Set<String> not = all(from);
        StringBuilder b = new StringBuilder();
        int ids = 0, words = 0;
        for (String s : all(to)) {
            if (not.contains(s) || (s.startsWith("#") ? ids++ >= 6 : words++ >= 6)) continue;
            b.append(b.length() == 0 ? "" : "\n").append(s);
        }
        return b.toString();
    }

    /** The app has names of its own for what's on that page, so it's known for sure when it isn't there yet. */
    static boolean sure(String marks) { int n = 0; for (String s : marks.split("\n")) if (s.startsWith("#")) n++; return n >= 2; }

    /** Whether this is the page with those marks. */
    static boolean there(Scene now, String marks) {
        if (marks.isEmpty()) return false;
        Set<String> has = all(now);
        int ids = 0, id = 0, words = 0, word = 0;
        for (String s : marks.split("\n")) { boolean y = has.contains(s); if (s.startsWith("#")) { ids++; if (y) id++; } else { words++; if (y) word++; } }
        // What's written changes from day to day, the app's own names don't.
        return ids >= 2 ? id >= 0.7 * ids : id + word >= 0.6 * (ids + words);
    }
}
