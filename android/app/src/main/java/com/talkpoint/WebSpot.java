package com.talkpoint;

import java.util.ArrayList;
import java.util.List;

/** Where to put the finger on something in a web page. Boxes are {left, top, right, bottom}, places {x, y}. Plain Java, so it can be tested. [feature: web taps] */
final class WebSpot {

    private WebSpot() {}

    private static final float[] OUT = {0.5f, 0.3f, 0.7f, 0.15f, 0.85f};          // from the middle outwards

    /** Words that high take more than one line. */
    static boolean lines(int high, float dp) { return high >= 34 * dp; }

    /**
     * box: what's visible of it, and whole: all of it. words: a link or a headline that's nothing but words, and whose box is bigger than they
     * are. letters: where some of them are, if that's known. over: windows that lie on top. beside: other things that can be pressed there, and
     * loose: links whose box is bigger than they are. within: things in it that can be pressed for themselves. The place, or null when a window
     * covers it.
     */
    static int[] of(int[] box, int[] whole, boolean words, List<int[]> letters, float dp, List<int[]> over, List<int[]> beside, List<int[]> loose, List<int[]> within) {
        int l = box[0], t = box[1], w = box[2] - l, h = box[3] - t;
        if (w <= 0 || h <= 0) return null;
        List<int[]> tries = new ArrayList<>(), known = new ArrayList<>();
        for (int[] x : letters) { int[] p = {(x[0] + x[2]) / 2, (x[1] + x[3]) / 2}; if (x[2] > x[0] && x[3] > x[1] && in(p, box)) known.add(p); }
        tries.addAll(known);
        if (words) {
            // A link in a text that's broken over two lines: its last line begins at the left, and its first one goes on to the right.
            int in = Math.min(Math.round(14 * dp), w / 2), up = Math.min(Math.round(11 * dp), h / 2);
            tries.add(new int[] {l + in, box[3] - 1 - up});
            tries.add(whole[3] > box[3] ? tries.size() - 1 : tries.size(), new int[] {box[2] - 1 - in, t + up});
        }
        for (float y : OUT) for (float x : OUT) tries.add(new int[] {l + Math.min(w - 1, Math.round(w * x)), t + Math.min(h - 1, Math.round(h * y))});
        // Something that lies behind all of it, like a card or the grey behind a question, isn't in the way.
        List<int[]> way = new ArrayList<>(), all, bars = new ArrayList<>();
        for (int[] b : beside) if (!behind(b, box)) way.add(b);
        // Of a bar that stays at the top or the bottom only its buttons are known, but all of it is in the way, and a little more.
        int more = words ? 0 : Math.round(12 * dp);
        for (int[] b : way) {
            if (b[1] > t && b[3] >= box[3]) bars.add(new int[] {l, b[1] - more, box[2], box[3]});
            else if (b[1] <= t && b[3] < box[3]) bars.add(new int[] {l, t, box[2], b[3] + more});
        }
        all = new ArrayList<>(way);
        for (int[] b : loose) if (!behind(b, box)) all.add(b);
        int[] p = first(tries, over, all, bars, within);
        if (p == null) p = first(tries, over, all, within);
        if (p == null) p = first(known, over, way, within);                       // its own letters are there, so the other link's aren't
        if (p == null) p = first(tries, over, all);                               // there's nothing of it but what's in it, and a page passes that on
        // Things all over it: then it's most likely a button in a bar that stays there, and they have moved under it.
        return p == null ? first(tries, over) : p;
    }

    private static boolean behind(int[] b, int[] box) { return b[0] <= box[0] && b[1] <= box[1] && b[2] >= box[2] && b[3] >= box[3]; }
    private static boolean in(int[] p, int[] b) { return p[0] >= b[0] && p[0] < b[2] && p[1] >= b[1] && p[1] < b[3]; }

    @SafeVarargs private static int[] first(List<int[]> tries, List<int[]>... not) {
        next: for (int[] p : tries) { for (List<int[]> l : not) for (int[] b : l) if (in(p, b)) continue next; return p; }
        return null;
    }
}
