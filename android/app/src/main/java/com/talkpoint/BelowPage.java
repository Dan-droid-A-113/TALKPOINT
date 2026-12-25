package com.talkpoint;

import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Looks for a button beyond the screen, in the app in front. What Android lists of a page is more than what's visible: a web page that
 * has loaded and most forms are listed down to their end. How it looks, and when it asks, is in Below. [feature: further down]
 */
final class BelowPage implements Below.Hands {

    /** What it needs from Talkpoint. */
    interface Host {
        /** Something's under way from now on, so "stop" means this. Returns what done() is told. */
        int begin();
        void done(int begun);
        void later(long ms, Runnable r);
        void say(String words);
        boolean asking();
        void ask(String title, String detail, String yes, Runnable go);
        /** name: where the label stands, in the thing itself. */
        void press(AccessibilityNodeInfo n, AccessibilityNodeInfo name, Rect at, String label, TalkService.Action a);
        /** That's what was meant. */
        void found();
        /** A line around it. null: none any more. */
        void outline(Rect at);
    }

    private static final int MOST = 9000, LOOK_MS = 2600, AFTER_MS = 500;        // so many things on a page, so long, and so long after the first one with that name
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "talkpoint-below"); t.setDaemon(true); return t; });

    private final TalkService s;
    private final Handler main;
    private final Host host;
    private final Below below = new Below(this);
    private TalkService.Action action = TalkService.Action.TAP;
    private int begun;
    private volatile int round;

    private AccessibilityNodeInfo list;                      // what scrolls
    private AccessibilityNodeInfo first;                     // what was at the top when the looking began
    private String firstWords;
    private final List<AccessibilityNodeInfo> watched = new ArrayList<>();        // a few things on the screen: when they move, the page moves

    BelowPage(TalkService s, Handler main, Host host) { this.s = s; this.main = main; this.host = host; }

    /** a: what's to be done with it, or null when it's only to be shown. none: it isn't there, and others can go on with the name. */
    void begin(String name, TalkService.Action a, Below.How how, Runnable none) {
        stop();
        action = a;
        first = null;
        begun = host.begin();
        below.begin(name, a != null, how, none);
    }

    void stop() { round++; below.stop(); outlined = null; main.removeCallbacks(follow); host.outline(null); }
    boolean busy() { return below.busy(); }

    // ------------------------------------------------------------------ looking

    /** The label's own thing, and what's pressed when it's tapped. */
    private static final class Place {
        final AccessibilityNodeInfo node, target;
        Place(AccessibilityNodeInfo node, AccessibilityNodeInfo target) { this.node = node; this.target = target; }
    }

    /** One look through the whole page. It runs beside everything else, because every step of it is a question to the app. */
    private final class Look {
        final List<String> names;
        final Rect scr;
        final int mine;
        final long began = SystemClock.uptimeMillis();
        long end = began + LOOK_MS;
        int count, area;
        AccessibilityNodeInfo list;
        final Map<AccessibilityNodeInfo, Integer> known = new HashMap<>();
        final List<Below.Hit> hits = new ArrayList<>();
        final List<AccessibilityNodeInfo> words = new ArrayList<>();
        AccessibilityNodeInfo inside;                        // what scrolls the things that are being looked at
        final Map<AccessibilityNodeInfo, AccessibilityNodeInfo> tops = new HashMap<>();             // of everything that scrolls, the highest words in it: not those of a bar that stays where it is
        final Map<AccessibilityNodeInfo, Integer> highs = new HashMap<>();

        Look(List<String> names, Rect scr, int mine) { this.names = names; this.scr = scr; this.mine = mine; }

        void at(AccessibilityNodeInfo n, int depth) {
            if (n == null || depth > 70 || ++count > MOST || SystemClock.uptimeMillis() > end || mine != round) return;
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            // The page beside this one, of several that can be swiped through: it's listed, but it isn't further down.
            if (b.left != b.right && (b.left >= scr.right || b.right <= scr.left || b.left > b.right)) return;
            boolean on = on(n, b, scr);
            String label = TalkService.ownLabel(n).trim();
            if (!label.isEmpty() && !(n.isEditable() && n.isFocused())) {
                if (on && words.size() < 60) words.add(n);
                if (on && inside != null && b.top < highs.getOrDefault(inside, Integer.MAX_VALUE)) { highs.put(inside, b.top); tops.put(inside, n); }
                if (label.length() <= 80) hit(n, label);
            }
            AccessibilityNodeInfo around = inside;
            if (on && n.isScrollable() && b.height() > b.width() / 3 && upright(n)) {
                inside = n;
                // Of several that scroll, the biggest one that still goes on.
                int size = b.width() * b.height() / 4 * (can(n, true) ? 4 : 1);
                if (size > area) { area = size; list = n; }
            }
            for (int i = 0, all = n.getChildCount(); i < all; i++) at(n.getChild(i), depth + 1);
            inside = around;
        }

        private void hit(AccessibilityNodeInfo n, String label) {
            double said = fits(names.get(0), label), best = said;
            for (int i = 1; i < names.size(); i++) best = Math.max(best, fits(names.get(i), label));
            if (best < 0.7) return;
            AccessibilityNodeInfo target = n;
            for (int up = 0; up < 6 && target != null && !TalkService.actionable(target); up++) target = target.getParent();
            Rect t = new Rect();
            if (target != null) target.getBoundsInScreen(t);
            boolean button = target != null && !TalkService.wholeScreen(t, scr);
            if (!button) { target = n; best -= 0.08; said -= 0.08; }                     // only words, or something as big as the page
            WebTap.outer(target, known, hits, label);                    // [feature: web taps]
            Integer before = known.get(target);
            if (before != null && hits.get(before).score >= best) return;
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            Below.Hit h = new Below.Hit(new Place(n, target), label, n.getViewIdResourceName(), best, on(n, b, scr), best > said);
            if (before != null) hits.set(before, h); else { known.put(target, hits.size()); hits.add(h); }
            if (best >= 0.98) end = Math.min(end, SystemClock.uptimeMillis() + AFTER_MS);
        }
    }

    /** "Send" isn't "Don't send": what turns a name round counts here as it does on the screen. */
    private static double fits(String name, String label) { return Below.fits(name, label) + Math.min(0, TalkService.named(name, label) - Fuzzy.score(name, label)); }

    /** It's on the screen, and enough of it to be seen. What's beyond the edge has its upper side below its lower one. */
    private boolean on(AccessibilityNodeInfo n, Rect b, Rect scr) {
        Rect r = new Rect(b);
        return n.isVisibleToUser() && b.left < b.right && b.top < b.bottom && r.intersect(scr) && r.height() >= Math.min(least, b.height());
    }

    private int least = 20;

    /** Goes up and down, and isn't pages beside each other. */
    private static boolean upright(AccessibilityNodeInfo n) {
        String c = String.valueOf(n.getClassName());
        if (c.contains("ViewPager") || c.contains("HorizontalScroll") || c.contains("Gallery") || c.contains("SeekBar") || c.contains("Spinner")) return false;
        AccessibilityNodeInfo.CollectionInfo of = n.getCollectionInfo();
        return of == null || !(of.getRowCount() == 1 && of.getColumnCount() > 1);
    }

    private static boolean can(AccessibilityNodeInfo n, boolean down) {
        int want = down ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        for (AccessibilityNodeInfo.AccessibilityAction a : n.getActionList()) if (a.getId() == want) return true;
        return false;
    }

    @Override public void find(List<String> names, Consumer<List<Below.Hit>> then) {
        final int mine = round;
        final Rect scr = s.screen();
        scr.top += Island.statusBar(s, s.windows()) / 2;
        least = Math.round(16 * s.getResources().getDisplayMetrics().density);
        WORK.execute(() -> {
            final Look l = new Look(names, scr, mine);
            try {
                // What Android remembers of the page can be from before it moved.
                if (Build.VERSION.SDK_INT >= 33) s.clearCache();
                AccessibilityWindowInfo w = s.frontWindow();
                AccessibilityNodeInfo root = w == null ? s.getRootInActiveWindow() : w.getRoot();
                l.at(root, 0);
            } catch (RuntimeException e) { Log.i(TalkService.TAG, "further down: " + e); }
            main.post(() -> {
                if (mine != round) return;
                list = l.list;
                if (first == null && list != null) { first = l.tops.get(list); firstWords = first == null ? "" : TalkService.ownLabel(first); }
                watched.clear();
                for (int i = 0; i < 5 && !l.words.isEmpty(); i++) watched.add(l.words.get(i * (l.words.size() - 1) / 4));
                log("further down: looked at " + l.count + " things in " + (SystemClock.uptimeMillis() - l.began) + " ms, " + l.hits.size() + " with such a name" + (list == null ? ", nothing scrolls" : can(list, true) ? ", it goes on" : ", this is the end")
                        + (l.words.isEmpty() ? "" : ", from " + Private.of(TalkService.ownLabel(l.words.get(0))) + " to " + Private.of(TalkService.ownLabel(l.words.get(l.words.size() - 1)))));
                then.accept(l.hits);
            });
        });
    }

    // ------------------------------------------------------------------ moving

    @Override public boolean home() {
        AccessibilityNodeInfo n = first;
        if (n == null || !n.refresh() || !firstWords.equals(TalkService.ownLabel(n))) return false;             // a list uses its rows again for others
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        if (b.top < b.bottom && n.isVisibleToUser()) return false;
        if (!watched.contains(n)) watched.add(n);
        return n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
    }

    @Override public boolean show(Below.Hit h) {
        Place p = (Place) h.node;
        if (!watched.contains(p.node)) watched.add(p.node);
        int bring = AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId();
        return p.node.performAction(bring) || p.target != p.node && p.target.performAction(bring);
    }

    @Override public boolean seen(Below.Hit h) {
        Place p = (Place) h.node;
        if (!p.node.refresh()) return false;
        Rect b = new Rect();
        p.node.getBoundsInScreen(b);
        return on(p.node, b, s.screen());
    }

    @Override public boolean more() { return list != null && list.refresh() && can(list, true); }

    @Override public boolean scroll(boolean down) {
        if (list == null || !list.refresh()) return false;
        return list.performAction(down ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    @Override public long page() {
        long sum = 17;
        Rect b = new Rect();
        for (AccessibilityNodeInfo n : watched) {
            boolean there = n.refresh();
            if (there) n.getBoundsInScreen(b);
            sum = sum * 31 + (there ? b.top * 4099L + b.bottom : 7);
        }
        return sum;
    }

    // ------------------------------------------------------------------ the rest is Talkpoint's

    private AccessibilityNodeInfo outlined;
    private long outlinedUntil;
    private boolean outlinedAsking;
    private final Runnable follow = this::follow;

    /** A line around it that stays with it, for as long as the question about it is open. */
    private void follow() {
        AccessibilityNodeInfo n = outlined;
        long now = SystemClock.uptimeMillis();
        Rect b = new Rect();
        boolean on = n != null && (outlinedAsking && host.asking() || now < outlinedUntil) && n.refresh();
        if (on) n.getBoundsInScreen(b);
        host.outline(on && b.left < b.right && b.top < b.bottom ? b : null);
        if (on) main.postDelayed(follow, 120); else outlined = null;
    }

    @Override public void mark(Below.Hit h, boolean asking) {
        host.found();
        Place p = (Place) h.node;
        Rect t = new Rect();
        p.target.getBoundsInScreen(t);
        outlined = TalkService.wholeScreen(t, s.screen()) ? p.node : p.target;
        outlinedAsking = asking;
        outlinedUntil = SystemClock.uptimeMillis() + (asking ? 600 : action == null ? 2500 : 500);
        main.removeCallbacks(follow);
        follow();
    }

    @Override public void press(Below.Hit h) {
        Place p = (Place) h.node;
        p.target.refresh();
        Rect b = new Rect();
        p.target.getBoundsInScreen(b);
        host.press(p.target, p.node, b, h.label, action == null ? TalkService.Action.TAP : action);
    }

    /** Only for tests: presses something on the screen in one way or another, to see which of them a page takes notice of. */
    void test(String name, String how) {
        final int mine = round;
        WORK.execute(() -> {
            final Look l = new Look(java.util.Collections.singletonList(name), s.screen(), mine);
            AccessibilityWindowInfo w = s.frontWindow();
            l.at(w == null ? null : w.getRoot(), 0);
            main.post(() -> {
                for (Below.Hit h : l.hits) {
                    if (!h.seen) continue;
                    AccessibilityNodeInfo n = ((Place) h.node).target;
                    Rect b = new Rect();
                    n.getBoundsInScreen(b);
                    boolean ok = false;
                    if (how.equals("focus")) ok = n.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS);
                    if (how.equals("input")) ok = n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    if (how.equals("gesture")) s.gestureTap(b.centerX(), b.centerY(), TalkService.Action.TAP);
                    else ok = n.performAction(AccessibilityNodeInfo.ACTION_CLICK) | ok;
                    Log.i(TalkService.TAG, "PRESS " + how + " " + n.getClassName() + " clickable=" + n.isClickable() + " enabled=" + n.isEnabled() + " at " + b.toShortString() + " -> " + ok);
                    return;
                }
                Log.i(TalkService.TAG, "PRESS nothing here with that name, " + l.count + " things");
            });
        });
    }

    @Override public void later(long ms, Runnable r) { host.later(ms, r); }
    @Override public long now() { return SystemClock.uptimeMillis(); }
    @Override public void say(String words) { host.say(words); }
    @Override public void ask(String title, String detail, String yes, Runnable go) { host.ask(title, detail, yes, go); }
    @Override public void missed(String words) { host.say(words); }
    @Override public void over() { host.done(begun); }
    @Override public void log(String words) { Log.i(TalkService.TAG, words); }
}
