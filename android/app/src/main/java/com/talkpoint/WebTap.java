package com.talkpoint;

import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Presses in a web page, in a browser or inside an app. Android's own "click" can come to nothing there: on a OnePlus with Android 15 and
 * on an emulator with Android 16 the page noticed none of it (December 2026), though Android said it had worked. A finger is always noticed.
 * So something in a web page is touched, where its name stands and nothing else can be pressed. Which place that is, is in WebSpot. [feature: web taps]
 */
final class WebTap {

    /** What it needs from Talkpoint. */
    interface Host {
        void touch(int x, int y, TalkService.Action a);
        void later(long ms, Runnable r);
    }

    private static final String SAYS = "AccessibilityNodeInfo.", ROLE = SAYS + "chromeRole";       // what Chrome and Android's WebView say about each thing on a page
    private static final int MOST = 600, LOOK_MS = 150, LETTERS_MS = 160;

    private final TalkService s;
    private final Host host;

    WebTap(TalkService s, Host host) { this.s = s; this.host = host; }

    static boolean web(AccessibilityNodeInfo n) { return n != null && n.getExtras().containsKey(ROLE); }
    private static String role(AccessibilityNodeInfo n) { return String.valueOf(n.getExtras().getCharSequence(ROLE)); }

    /**
     * Touches it when it's in a web page. thing: what's pressed. words: where its name stands, null when that's the same. covered: called when
     * something else lies on it. False when it's in no web page, or not on the screen, and nothing was done.
     */
    boolean press(AccessibilityNodeInfo thing, AccessibilityNodeInfo words, TalkService.Action a, Runnable covered) {
        if (!web(thing)) return false;
        final AccessibilityNodeInfo name = words != null && words.refresh() && !box(words).isEmpty() ? words : thing;
        if (box(name).isEmpty()) return false;
        float dp = s.getResources().getDisplayMetrics().density;
        // The box of a headline is as wide as the page, and the link in it may be short. Where its letters are, the page often only says when it's asked a second time.
        if (words(name, dp) && letters(name).isEmpty()) host.later(LETTERS_MS, () -> { if (!go(thing, name, dp, a)) covered.run(); });
        else if (!go(thing, name, dp, a)) covered.run();
        return true;
    }

    /** A headline, or words that take more than one line: its box is bigger than it is. */
    private static boolean words(AccessibilityNodeInfo n, float dp) {
        String r = role(n);
        if (!r.equals("link") && !r.equals("heading") && !r.equals("staticText") || n.getExtras().containsKey(SAYS + "hasImage")) return false;
        // Newer ones give the words of a link as its description. If that's another name for a picture or a card, the first places tried are in it as well.
        if (n.getText() == null && (!r.equals("link") || n.getContentDescription() == null)) return false;
        int[] all = whole(n);
        if (!r.equals("heading") && !WebSpot.lines(all[3] - all[1], dp)) return false;
        for (int i = 0, k = n.getChildCount(); i < k; i++) { AccessibilityNodeInfo c = n.getChild(i); if (c != null && !role(c).equals("staticText") && !role(c).equals("inlineTextBox")) return false; }
        return true;
    }

    /** A headline and the link in it are both listed, with the same words. Only the inner one stays. */
    static void onlyInner(List<TalkService.Target> l) {
        List<TalkService.Target> gone = new ArrayList<>();
        for (TalkService.Target o : l) if (web(o.node)) for (TalkService.Target i : l)
            if (i != o && !i.bounds.equals(o.bounds) && o.bounds.contains(i.bounds) && same(i.label, o.label) && web(i.node)) { gone.add(o); break; }
        l.removeAll(gone);
    }

    /** The same for what's further down: a headline that was found just before the link in it isn't a second thing with that name. */
    static void outer(AccessibilityNodeInfo inner, java.util.Map<AccessibilityNodeInfo, Integer> known, List<Below.Hit> hits, String label) {
        if (known.isEmpty() || !web(inner)) return;
        AccessibilityNodeInfo p = inner.getParent();
        for (int up = 0; up < 3 && p != null; up++, p = p.getParent()) {
            Integer at = known.get(p);
            if (at == null || !same(hits.get(at).label, label)) continue;
            known.remove(p);
            known.put(inner, at);
            hits.set(at, new Below.Hit(null, "", "", 0, false, false));                 // its place is taken by the inner one right after this
            return;
        }
    }

    private static boolean same(String a, String b) { return !a.trim().isEmpty() && a.trim().equalsIgnoreCase(b.trim()); }

    private boolean go(AccessibilityNodeInfo thing, AccessibilityNodeInfo name, float dp, TalkService.Action a) {
        name.refresh();
        Rect b = box(name);
        long began = SystemClock.uptimeMillis();
        boolean words = words(name, dp);
        List<int[]> letters = words ? letters(name) : new ArrayList<>();
        Around r = new Around(thing, name, b, dp);
        r.look(root(thing), 0);
        int[] p = WebSpot.of(ints(b), whole(name), words, letters, dp, over(thing), r.beside, r.loose, r.within);
        Log.i(TalkService.TAG, "in a web page: " + (p == null ? "a window lies on it" : "touching it at " + p[0] + "," + p[1]) + " of " + b.toShortString() + (words ? ", words with " + letters.size() + " letters" : "") + ", " + (r.beside.size() + r.loose.size()) + " beside, " + r.within.size() + " within, " + r.count + " things in " + (SystemClock.uptimeMillis() - began) + " ms");
        if (p == null) return false;
        host.touch(p[0], p[1], a);
        return true;
    }

    /** What's on the screen of it. */
    private Rect box(AccessibilityNodeInfo n) {
        Rect b = new Rect(), none = new Rect();
        n.getBoundsInScreen(b);
        return !n.isVisibleToUser() || b.left >= b.right || b.top >= b.bottom || !b.intersect(s.screen()) || b.width() < 4 || b.height() < 4 ? none : b;          // words that only a screen reader is meant to find are one dot big
    }

    private static int[] ints(Rect b) { return new int[] {b.left, b.top, b.right, b.bottom}; }

    /** All of it, also what's beyond the edge of the page: Chrome cuts that off, and says so. */
    private static int[] whole(AccessibilityNodeInfo n) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        Bundle x = n.getExtras();
        return new int[] {b.left, Math.min(b.top, x.getInt(SAYS + "unclippedTop", b.top)), b.right, Math.max(b.bottom, x.getInt(SAYS + "unclippedBottom", b.bottom))};
    }

    /** Where some of its letters are, the first ones first. */
    private static List<int[]> letters(AccessibilityNodeInfo n) {
        List<int[]> out = new ArrayList<>();
        int all = n.getText() == null ? 0 : Math.min(60, n.getText().length());
        if (Build.VERSION.SDK_INT < 26 || all == 0) return out;
        try {
            Bundle a = new Bundle();
            a.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0);
            a.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, all);
            if (!n.refreshWithExtraData(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, a)) return out;
            Parcelable[] p = n.getExtras().getParcelableArray(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY);
            for (int i = Math.min(1, all - 1); p != null && i < p.length; i += 5) if (p[i] instanceof RectF) {
                RectF f = (RectF) p[i];
                if (f.width() >= 1 && f.height() >= 4) out.add(new int[] {Math.round(f.left), Math.round(f.top), Math.round(f.right), Math.round(f.bottom)});
            }
        } catch (RuntimeException e) { Log.i(TalkService.TAG, "in a web page: no letters, " + e); }
        return out;
    }

    private static AccessibilityNodeInfo root(AccessibilityNodeInfo n) {
        AccessibilityWindowInfo w = n.getWindow();
        AccessibilityNodeInfo r = w == null ? null : w.getRoot();
        if (r != null) return r;
        r = n;
        for (int up = 0; up < 80; up++) { AccessibilityNodeInfo p = r.getParent(); if (p == null) break; r = p; }
        return r;
    }

    /** The keyboard, and other windows on top of the page. Talkpoint's own let a touch through. */
    private List<int[]> over(AccessibilityNodeInfo n) {
        List<int[]> out = new ArrayList<>();
        try {
            Rect scr = s.screen();
            for (AccessibilityWindowInfo w : s.getWindows()) {                       // the one on top comes first
                if (w.getId() == n.getWindowId()) break;
                if (w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
                Rect b = new Rect();
                w.getBoundsInScreen(b);
                if (!TalkService.wholeScreen(b, scr)) out.add(ints(b));
            }
        } catch (RuntimeException ignored) {}
        return out;
    }

    /** What else can be pressed where the name stands. */
    private static final class Around {
        final AccessibilityNodeInfo thing, name;
        final Rect box;
        final float dp;
        final List<int[]> beside = new ArrayList<>(), loose = new ArrayList<>(), within = new ArrayList<>();
        final long end = SystemClock.uptimeMillis() + LOOK_MS;
        int count;

        Around(AccessibilityNodeInfo thing, AccessibilityNodeInfo name, Rect box, float dp) { this.thing = thing; this.name = name; this.box = box; this.dp = dp; }

        private boolean over(int depth) { return depth > 80 || ++count > MOST || SystemClock.uptimeMillis() > end; }

        /** True when the thing is n or in it. Only what lies there is looked into. */
        boolean look(AccessibilityNodeInfo n, int depth) {
            if (n == null || over(depth)) return false;
            if (n.equals(thing)) {
                if (!n.equals(name)) for (int i = 0, all = n.getChildCount(); i < all; i++) inside(n.getChild(i), depth + 1);
                else for (int i = 0, all = n.getChildCount(); i < all; i++) under(n.getChild(i), depth + 1);
                return true;
            }
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            boolean none = b.left >= b.right || b.top >= b.bottom, has = false;
            if (!none && !Rect.intersects(b, box)) return false;
            for (int i = 0, all = n.getChildCount(); i < all; i++) has |= look(n.getChild(i), depth + 1);
            if (!has && !none) add(n, beside);
            return has;
        }

        /** In the thing. True when the name is n or in it. */
        private boolean inside(AccessibilityNodeInfo n, int depth) {
            if (n == null || over(depth)) return false;
            if (n.equals(name)) return true;
            boolean has = false;
            for (int i = 0, all = n.getChildCount(); i < all; i++) has |= inside(n.getChild(i), depth + 1);
            if (!has) add(n, within);
            return has;
        }

        private void under(AccessibilityNodeInfo n, int depth) {
            if (n == null || over(depth)) return;
            for (int i = 0, all = n.getChildCount(); i < all; i++) under(n.getChild(i), depth + 1);
            add(n, within);
        }

        private void add(AccessibilityNodeInfo n, List<int[]> to) {
            if (!TalkService.actionable(n) || !n.refresh() || !n.isVisibleToUser()) return;           // what's remembered of it can be from before the page moved
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            if (Rect.intersects(b, box)) (to == beside && words(n, dp) ? loose : to).add(ints(b));
        }
    }
}
