package com.talkpoint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * A button that isn't on the screen yet: "tap submit", and Submit is at the end of the form. A web page that has loaded, and most forms,
 * list everything on them, also what's further down, so Android can be asked to bring it. A long list only gets its next rows while it's
 * scrolled, so there it looks on, page by page. Whatever sends, pays or deletes is only pressed after a yes, because nobody has seen it
 * before. Plain Java, so it can be tested with made-up pages. What's said is in BelowSay, the Android side in BelowPage. [feature: further down]
 */
final class Below {

    /** Something with that name on the page. */
    static final class Hit {
        final Object node;                                   // the page's own thing
        final String label, id;
        final double score;
        final boolean seen;                                  // it's on the screen
        final boolean other;                                 // it's only another word for what was said: "Send" for "submit"
        Hit(Object node, String label, String id, double score, boolean seen, boolean other) { this.node = node; this.label = label; this.id = id == null ? "" : id; this.score = score; this.seen = seen; this.other = other; }
    }

    interface Hands {
        /** Everything that's called that or nearly that, in the order of the page, also what isn't on the screen. names: what was said, and other words for it. Looking through a big page takes a moment. */
        void find(List<String> names, Consumer<List<Hit>> then);
        /** Android brings it into view. False when it can't. */
        boolean show(Hit h);
        /** Whether it's on the screen now. */
        boolean seen(Hit h);
        /** Whether the page goes on further down. */
        boolean more();
        /** One page further. False when it doesn't go on. */
        boolean scroll(boolean down);
        /** Back to what was at the top of the screen when the looking began, in one go. False when the page doesn't know that any more. */
        boolean home();
        /** Different as soon as something on the screen has moved. */
        long page();
        void later(long ms, Runnable r);
        long now();
        void say(String words);
        /** Shows which one is meant. */
        void mark(Hit h, boolean asking);
        void ask(String title, String detail, String yes, Runnable go);
        void press(Hit h);
        /** It isn't there. */
        void missed(String words);
        /** Looking is over, however it ended. A question may still be open. */
        void over();
        void log(String words);
    }

    /** How hard to look: only at what the page lists; by scrolling as well when it's something that's usually at the end of a page; or by scrolling, whatever it is. */
    enum How { LISTED, USUAL, ALWAYS }

    private static final double SURE = 0.88;
    private static final int PAGES = 6, FAR = 20;            // so many pages it goes down by itself, and so many when it was told to look further

    private final Hands h;
    private int run;
    private boolean busy;

    private String name = "";
    private List<String> names = new ArrayList<>();
    private boolean press, yes;                              // it's to be pressed, and not only shown; that was said yes to
    private int pages, still, brought, most;

    Below(Hands h) { this.h = h; }

    boolean busy() { return busy; }
    void stop() { run++; busy = false; }

    /**
     * Looks for it beyond the screen. press: it was to be tapped. none: called instead of saying anything when it isn't on the page and
     * nobody asked to scroll for it, so that others can go on with the name.
     */
    void begin(String what, boolean press, How how, Runnable none) {
        final int mine = ++run;
        busy = true;
        yes = false;
        name = what.replaceFirst("^(?:the|a|an) ", "");
        names = new ArrayList<>(Arrays.asList(name));
        names.addAll(BelowSay.others(Fuzzy.normalize(name)));
        this.press = press;
        pages = still = brought = 0;
        most = how == How.ALWAYS ? FAR : PAGES;
        final boolean on = how == How.ALWAYS || how == How.USUAL && BelowSay.usual(Fuzzy.normalize(what));
        h.find(names, hits -> {
            if (mine != run) return;
            // The same word anywhere on the page comes before another word for it.
            for (boolean other : new boolean[] {false, true}) {
                Hit there = best(hits, true, other), further = best(hits, false, other);
                if (there != null) { found(there, 1); return; }
                if (further != null) { bring(further, many(hits, further)); return; }
            }
            if (!on || !h.more()) {
                done();
                if (how == How.ALWAYS) h.missed("There's no “" + name + "” on this page"); else none.run();
                return;
            }
            h.say("Looking further down for “" + name + "”…");
            on();
        });
    }

    private void done() { busy = false; h.over(); }

    /**
     * How well a label fits what was said, 0 to 1. A button often says more than its name: "Finish attempt", "Submit your application",
     * "Save and submit". Numbers have to be the same ones.
     */
    static double fits(String said, String label) {
        String q = Fuzzy.normalize(said), l = Fuzzy.normalize(label);
        if (q.isEmpty() || l.isEmpty()) return 0;
        if (q.equals(l)) return 1;
        String within = " " + l + " ";
        for (String w : q.split(" ")) if (w.matches(".*\\d.*") && !within.contains(" " + w + " ")) return 0;
        int more = l.split(" ").length - q.split(" ").length;
        if (more > 0 && more <= 4 && (l.startsWith(q + " ") || l.endsWith(" " + q))) return (l.startsWith(q + " ") ? 0.96 : 0.93) - 0.01 * more;
        return Fuzzy.score(said, label);
    }

    /** The best one, and of several that are as good the first one. */
    private static Hit best(List<Hit> l, boolean seen, boolean other) {
        Hit b = null;
        for (Hit x : l) if (x.seen == seen && x.other == other && x.score >= SURE && (b == null || x.score > b.score + 0.03)) b = x;
        return b;
    }

    private static int many(List<Hit> l, Hit like) { int n = 0; for (Hit x : l) if (x.other == like.other && x.score >= like.score - 0.03 && x.score >= SURE) n++; return n; }

    private void later(long ms, Runnable r) { final int mine = run; h.later(ms, () -> { if (mine == run) r.run(); }); }
    private Consumer<List<Hit>> guard(Consumer<List<Hit>> c) { final int mine = run; return x -> { if (mine == run) c.accept(x); }; }

    // ------------------------------------------------------------------ it's listed, but not on the screen

    private void bring(Hit x, int many) {
        brought++;
        h.log("further down: it's listed" + (many > 1 ? ", " + many + " of them" : "") + (x.other ? ", by another word" : ""));
        h.say("“" + shortly(x.label) + "” is further down. Going there…");
        final long before = h.page();
        final boolean goes = h.show(x);
        wait(x, many, before, h.now() + (goes ? 1800 : 0), 0);
    }

    /** Until it's there and nothing moves any more. When Android doesn't bring it, the page is scrolled until it comes. */
    private void wait(Hit x, int many, long was, long until, int turns) {
        later(turns == 0 ? 150 : 130, () -> {
            long now = h.page();
            if (now == was && h.seen(x) || h.seen(x) && turns > 40) { found(x, many); return; }
            if (h.now() < until) { wait(x, many, now, until, turns + 1); return; }
            if (pages++ >= FAR || !h.scroll(true)) { back("I couldn't get to “" + shortly(x.label) + "”"); return; }
            wait(x, many, h.page(), h.now() + 700, turns + 1);
        });
    }

    // ------------------------------------------------------------------ it may come while scrolling

    private void on() {
        final long was = h.page();
        if (!h.scroll(true)) { ended(); return; }
        pages++;
        settle(was, h.page(), h.now() + 1600, () -> {
            final boolean moved = h.page() != was;               // finding looks at other things on the screen, so that's asked before
            h.find(names, guard(hits -> {
                Hit there = best(hits, true, false), further = best(hits, false, false);
                if (there != null) { found(there, 1); return; }
                if (further != null) { bring(further, many(hits, further)); return; }
                still = moved ? 0 : still + 1;
                if (still >= 2 || !h.more()) { ended(); return; }
                if (pages >= most) { back("I looked through " + pages + " pages and didn't find “" + name + "”" + (most < FAR ? ". Say “look further down” to go on" : "")); return; }
                on();
            }));
        });
    }

    /** Waits until the page has moved and stands still again. */
    private void settle(long was, long last, long until, Runnable then) {
        later(140, () -> {
            long now = h.page();
            if (now == last && (now != was || h.now() > until - 900) || h.now() > until) then.run(); else settle(was, now, until, then);
        });
    }

    /** At the end of the page. What's there may have another word on it. */
    private void ended() {
        if (names.size() < 2) { nowhere(); return; }
        h.find(names, guard(hits -> { Hit other = best(hits, true, true); if (other != null) found(other, 1); else nowhere(); }));
    }

    private void nowhere() { back(pages <= 1 ? "There's no “" + name + "” on this page" : "I looked down to the end, and there's no “" + name + "”"); }

    /** Not found, so the page goes back to where it was. */
    private void back(String words) {
        h.log("further down: not found after " + pages + " pages");
        final int[] left = {Math.min(pages, FAR)};
        final Runnable over = () -> { h.log("further down: back again, " + (h.more() ? "the page goes on from here" : "this is its end")); done(); h.missed(words); };
        final Runnable[] up = {null};
        up[0] = () -> {
            final long was = h.page();
            if (left[0]-- <= 0 || !h.scroll(false)) { over.run(); return; }
            settle(was, h.page(), h.now() + 1600, up[0]);             // a slow phone only begins to move after a while, and told again meanwhile it goes one page instead of two
        };
        final long was = h.page();
        if (left[0] > 0 && h.home()) settle(was, h.page(), h.now() + 1600, over); else up[0].run();
    }

    // ------------------------------------------------------------------ there it is

    private void found(Hit x, int many) {
        if (!h.seen(x) && brought < 4) { bring(x, many); return; }                                 // somebody scrolled meanwhile
        h.log("further down: there it is, after " + pages + " pages" + (many > 1 ? ", one of " + many : ""));
        done();
        if (yes) { h.press(x); return; }
        final int mine = run;
        final Runnable go = () -> {
            if (mine != run) return;
            yes = true;
            if (!h.seen(x) && brought < 4) { busy = true; bring(x, 1); } else h.press(x);
        };
        String ask = !press ? null : many > 1 ? "There are " + many + " with that name. This is the first one further down"
                : x.other ? "There's no “" + name + "” here, only this" : Guard.chosen(x.label, x.id) != Guard.Say.GO || Guard.press(name, "") != Guard.Say.GO || BelowSay.ends(x.label) ? pages + brought > 0 ? "It was further down on the page" : "It's on this page" : null;
        h.mark(x, ask != null);
        if (!press) h.say("Here's “" + shortly(x.label) + "”");
        else if (ask != null) h.ask("Press " + (many > 1 ? "this " : "") + "“" + shortly(x.label) + "”?", ask, "Press", go);
        else go.run();
    }

    private static String shortly(String s) { s = s.trim().replaceAll("\\s+", " "); return s.length() > 40 ? s.substring(0, 40) + "…" : s; }
}
