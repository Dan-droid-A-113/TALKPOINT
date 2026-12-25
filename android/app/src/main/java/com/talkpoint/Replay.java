package com.talkpoint;

import java.util.function.Consumer;

/**
 * Does a recording again. It never taps where something used to be: it looks for the thing itself, waits for slow pages,
 * scrolls to it, and puts away adverts that are in the way. What it can't find it leaves to the person, says so, and goes on
 * after that. Before it pays or orders it asks, and before it sends something there's time to say stop.
 *
 * [feature: record action] Plain Java, so it can be tested on a computer. RecordMode gives it a phone to work with.
 */
final class Replay {

    interface Hands {
        Scene scene();                                   // what's on the screen now
        long now();
        void later(long ms, Runnable r);                 // forgotten when this is stopped
        void say(String words);
        void log(String words);
        boolean open(String app, boolean fresh);         // false when it isn't on this phone
        void touch(Recording.Do how, int x, int y, int ms);
        void drag(int[] path, int ms);
        void scroll(Scene.Thing list, String way);       // most of a page. list: null for the middle of the screen
        boolean write(Scene.Thing box, String text);
        void enter();
        void back();
        void home();
        void shade(boolean settings);
        void close(String app, String called, Consumer<Boolean> done);
        void command(String words);                      // one of Talkpoint's own
        boolean idle();                                  // and that is done
        void ask(String title, String detail, String yes, Runnable go, Runnable no);
        void countdown(String what, Runnable go);        // time to say stop, which ends all this
        boolean held(String what, String detail);        // during a test: nothing leaves the phone
        boolean offLimits(String app);
        String called(String app);
        void ended(boolean done, String words);
    }

    static final int LOOK = 250;
    private static final int WAIT = 14_000, FIRST = 25_000, YOURS = 180_000;

    private final Hands hands;
    private Recording rec;
    private int i;
    private boolean on, waits;                           // waits: it's the person's turn
    private int run;                                     // goes up at every start and stop, so that what was still planned is dropped

    // the step it's at
    private long since, looked, changedAt, scrolledAt, before, print;
    private boolean changed, sure, tried, freshTried, up, keysAway, searched, similar, loose, refused;       // similar: something is only called like it. loose: that will do, after a question. refused: it wasn't that
    private int patience, scrolls, mostScrolls, still, adverts;
    private Recording.Step search;                       // it was found by scrolling
    private Scene.Thing found;
    private String lastSaid = "";

    Replay(Hands hands) { this.hands = hands; }

    boolean on() { return on; }
    boolean waits() { return on && waits; }
    String name() { return rec == null ? "" : rec.name; }

    void begin(Recording r) {
        stop();
        rec = r;
        on = true;
        waits = false;
        i = 0;
        told = "";
        adverts = 0;
        search = null;
        before = 0;
        patience = 0;
        hands.log("recording: " + r.steps.size() + " steps begin");
        say("“" + r.name + "”: " + r.size() + ". Say “stop” to end it");
        next();
    }

    /** Nothing more happens. */
    void stop() { on = waits = false; run++; }

    private void say(String s) { lastSaid = s; hands.say(s); }

    private void later(long ms, Runnable r) {
        final int mine = run;
        hands.later(ms, () -> { if (on && mine == run) r.run(); });
    }

    private void end(boolean done, String words) {
        if (!on) return;
        hands.log("recording " + (done ? "done" : "stopped at step " + (i + 1) + " of " + rec.steps.size()));
        stop();
        hands.ended(done, words);
    }

    private Recording.Step step() { return rec.steps.get(i); }

    /** This step is done. It takes a moment until that can be seen, so the next one waits for it, but not for ever. */
    private void done(long print) {
        i++;
        search = null;
        before = print;
        patience = 0;
        if (i < rec.steps.size()) patience = Math.max(700, Math.min(6000, step().gap));
        later(LOOK + 100, this::next);
    }

    // ------------------------------------------------------------------ one step after the other

    private void next() {
        if (i >= rec.steps.size()) { end(true, "Done: “" + rec.name + "”"); return; }
        Recording.Step s = step();
        waits = false;
        since = looked = hands.now();
        changedAt = scrolledAt = print = 0;
        changed = before == 0;
        sure = tried = freshTried = up = keysAway = searched = similar = loose = refused = false;
        scrolls = still = 0;
        mostScrolls = 0;
        found = null;
        hands.log("step " + (i + 1) + "/" + rec.steps.size() + ": " + s.what);
        switch (s.what) {
            case OPEN: open(s); break;
            case SCROLL: scroll(s); break;
            case TAP: case HOLD: case DOUBLE: case TYPE: say((i + 1) + " of " + rec.steps.size() + ": " + Recording.say(s)); look(); break;
            case CLOSE:                                   // a message that was just sent gets a moment to leave
                later(1300, () -> hands.close(s.app, s.called, ok -> { if (on && i < rec.steps.size() && step() == s) done(0); }));
                break;
            case SAY:
                hands.command(s.text);
                later(900, this::commandDone);
                break;
            case HAND: yours(s); break;
            default: settled(() -> plain(s));
        }
    }

    /** Things that need nothing on the screen to be found, but the page before them. */
    private void plain(Recording.Step s) {
        long p = hands.scene().print();
        switch (s.what) {
            case SWIPE: {
                Scene c = hands.scene();
                int[] px = new int[s.path.length];
                for (int k = 0; k < px.length; k++) px[k] = Math.round(s.path[k] * ((k & 1) == 0 ? c.width - 1 : c.height - 1));
                hands.drag(px, Math.max(80, s.ms));
                break;
            }
            case ENTER: if (sends(s)) { sending(s); return; } hands.enter(); break;
            case BACK:
                if (s.text.isEmpty()) back(s.n); else until(s, hands.scene().front, 0);
                return;
            case HOME: hands.home(); break;
            case SHADE: hands.shade(false); break;
            default:
        }
        done(p);
    }

    /** The enter key sends in many chats, so there's time to say stop there as well. */
    private boolean sends(Recording.Step s) { return s.way.equals("send") || i > 0 && rec.steps.get(i - 1).what == Recording.Do.TYPE && Recording.writes(rec.steps.get(i - 1).spot); }

    private void sending(Recording.Step s) {
        if (hands.held("send", "the enter key in a recording")) { done(0); return; }
        String text = written();
        if (!text.isEmpty() && !there(hands.scene(), text)) { hands.log("the text isn't there"); cannot(s, false); return; }
        final int at = i;
        hands.countdown(text.isEmpty() ? "Sending" : "Sending “" + Spot.cut(text, 40) + "”", () -> { if (!on || i != at) return; long b = hands.scene().print(); hands.enter(); done(b); });
    }

    private void back(int n) {
        back(n, 0);
    }

    /** Back until the page is there that it led to then. How many lie between can be different today. */
    private void until(Recording.Step s, String app, int n) {
        Scene c = hands.scene();
        if (Trail.there(c, s.text) || n >= s.n + (Trail.sure(s.text) ? 1 : 0)) { done(0); return; }
        // Out of the app altogether: then it begins at its first page again, and that's as far back as it goes.
        if (n > 0 && !c.front.equals(app)) { hands.log("back out of the app, so it's opened again"); hands.open(app, false); done(0); return; }
        hands.back();
        later(700, () -> until(s, app, c.keys >= 0 ? n : n + 1));
    }

    /** What was written down is a real step back. With the keyboard open now, the first one only puts that away. */
    private void back(int n, int keys) {
        boolean up = keys < 2 && hands.scene().keys >= 0;
        hands.back();
        if (up) later(700, () -> back(n, keys + 1)); else if (n > 1) later(700, () -> back(n - 1, 0)); else done(0);
    }

    private void commandDone() {
        if (!hands.idle() && hands.now() - since < 125_000) { later(300, this::commandDone); return; }
        later(500, () -> done(0));
    }

    /** Waits until the step before has shown on the screen and nothing moves any more. What comes now looks for nothing, so it isn't much quicker than the person was. */
    private void settled(Runnable then) {
        boolean still = watch(hands.scene());
        if (still && hands.now() - since >= Math.min(2500, 0.7 * step().gap)) then.run(); else later(LOOK, () -> settled(then));
    }

    /** Looks whether the page has changed since the step before, and stands still now. */
    private boolean watch(Scene c) {
        long now = hands.now(), p = c.print();
        if (!changed && (p != before || now - since >= patience)) { changed = true; changedAt = now; }
        boolean same = p == print;
        print = p;
        // Something always moves on some pages, a video or a clock, so after a while that doesn't count.
        return changed && (same || now - Math.max(changedAt, scrolledAt) > 1400);
    }

    private void open(Recording.Step s) {
        if (hands.offLimits(s.app)) { yours(s); return; }
        Scene c = hands.scene();
        boolean there = c.front.equals(s.app);
        if (there && !s.fresh) { settled(() -> opened()); return; }                 // it's in front already, so only the step before has to be done
        final Scene was = there ? c : null;
        if (!hands.open(s.app, s.fresh)) { end(false, (s.called.isEmpty() ? "That app" : s.called) + " isn't on this phone, so “" + rec.name + "” can't go on"); return; }
        say("Opening " + (s.called.isEmpty() ? "the app" : s.called));
        opening(s, was);
    }

    /** was: the page it was on, when it was in front already and starts anew. */
    private void opening(Recording.Step s, Scene was) {
        Scene c = hands.scene();
        long waited = hands.now() - since;
        if (c.front.equals(s.app) && (was == null || waited > 700 && c.still(was) < 0.5 || waited > 3000)) { later(was == null ? 0 : 500, this::opened); return; }
        if (waited > 12_000) { end(false, (s.called.isEmpty() ? "The app" : s.called) + " didn't open"); return; }
        later(LOOK, () -> opening(s, was));
    }

    private void opened() { i++; before = 0; patience = 0; later(300, this::next); }

    // ------------------------------------------------------------------ scrolling

    private void scroll(Recording.Step s) {
        Recording.Step n = i + 1 < rec.steps.size() ? rec.steps.get(i + 1) : null;
        boolean target = n != null && n.spot != null && n.what != Recording.Do.SCROLL && n.spot.app.equals(s.spot == null ? n.spot.app : s.spot.app), across = s.way.equals("left") || s.way.equals("right");
        if (target && !across) {                          // lists change, so what counts is getting there, not how far it was
            long b = before;
            int p = patience;
            i++;
            next();                                       // sets everything back for the step that looks for it…
            before = b;
            patience = p;
            changed = b == 0;
            search = s;                                   // …which scrolls until it's there
            mostScrolls = Math.min(40, s.n * 3 + 5);
            return;
        }
        settled(() -> times(s, s.n));
    }

    private void times(Recording.Step s, int n) {
        Scene c = hands.scene();
        hands.scroll(list(c, s), s.way);
        if (n > 1) later(700, () -> times(s, n - 1)); else done(c.print());
    }

    /** The list that was scrolled then, in what's on the screen now. */
    private static Scene.Thing list(Scene c, Recording.Step s) {
        if (s.spot == null) return null;
        Scene.Thing best = null;
        double top = 0;
        for (Scene.Thing t : c.all) {
            if (!t.scroll || t.width() <= 0 || t.height() <= 0) continue;
            double v = (Spot.sameId(s.spot.id, t.id) ? 1 : 0) + (1 - Math.min(1, Math.abs(s.spot.x - (double) t.cx() / c.width) + Math.abs(s.spot.y - (double) t.cy() / c.height)))
                    + (1 - Math.min(1, Math.abs(s.spot.w - (double) t.width() / c.width) + Math.abs(s.spot.h - (double) t.height() / c.height)));
            if (v > top) { top = v; best = t; }
        }
        return top > 1.2 ? best : null;
    }

    // ------------------------------------------------------------------ finding it

    private void look() {
        Recording.Step s = step();
        Scene c = hands.scene();
        long now = hands.now(), waited = now - since;
        boolean calm = watch(c);
        looked = now;
        if (hands.offLimits(c.front) && !c.front.equals(s.spot.app)) { elsewhere(c.front, now); return; }
        boolean blind = s.spot.id.isEmpty() && s.spot.label.isEmpty() && s.spot.kind.isEmpty() && !s.spot.box;
        if (blind) {                                      // only a place, in a game or a picture
            if (calm && waited > 500) { press(s, c, null, new int[] {Math.round(s.spot.x * c.width), Math.round(s.spot.y * c.height)}); return; }
            later(LOOK, this::look);
            return;
        }
        Scene.Found f = c.find(s.spot);
        if (f != null && !f.sure && !sure && !loose) {    // "Ghee Masala Dosa" for "Masala Dosa": the right one may be further down, or still on its way
            similar = !refused;
            if (refused || search != null || waited < 2500 || scrollable(c)) f = null;
        }
        if (f != null && !f.same && waited < 2000) f = null;       // a suggestion with the same words can be there before the row itself is
        boolean ready = f != null && found != null && f.thing.same(found) && changed, covered = false;              // seen twice in the same place
        found = f == null ? null : f.thing;
        if (ready) {
            int[] p = c.touch(f.thing, s.spot.px, s.spot.py);
            covered = p == null;
            boolean whole = search == null || f.thing.height() > 0.5 * s.spot.h * c.height;       // it has only just come in at the edge
            if (p != null && whole) {
                if ((f.other != null || !f.sure) && !sure) { which(s, c, f); return; }
                press(s, c, f.thing, p);
                return;
            }
        }
        if ((f == null || ready) && missing(s, c, f, covered, now, waited, calm)) return;
        later(LOOK, this::look);
    }

    private String told = "";
    private long toldAt;

    /** A payment app or one of Android's own questions is in front. That's the person's business, and this step waits until it's gone. */
    private void elsewhere(String app, long now) {
        if (!told.equals(app)) {
            told = app;
            toldAt = now;
            say(Recorder.passing(app) ? "Android asks something. Answer it yourself, then I go on" : "Your turn in " + (hands.called(app).isEmpty() ? "this app" : hands.called(app)) + ". I go on when that's done");
        }
        if (now - toldAt > YOURS) { end(false, "“" + rec.name + "” stopped, because nothing happened for a while"); return; }
        since = now;
        found = null;
        print = 0;
        later(700, this::look);
    }

    /** It isn't there, or something lies over it, or it has only just come in at the edge. True when that's being taken care of. */
    private boolean missing(Recording.Step s, Scene c, Scene.Found f, boolean covered, long now, long waited, boolean calm) {
        int limit = Math.max(i > 0 && rec.steps.get(i - 1).what == Recording.Do.OPEN || i <= 1 ? FIRST : WAIT, Math.min(40_000, 2 * s.gap));
        if (s.maybe && waited > 2500) { hands.log("not there, and not needed"); done(0); return true; }
        if (!calm) { if (waited > limit) { cannot(s, f != null); return true; } return false; }
        // It's under the keyboard, which "back" puts away.
        if (f != null && c.keys >= 0 && f.thing.bottom > c.keys && !keysAway) { keysAway = true; hands.log("the keyboard is in the way"); hands.back(); print = 0; later(700, this::look); return true; }
        // Typed into a search box, and what should come up doesn't: this one wants enter.
        if (i > 0 && !searched && waited > 3000 && rec.steps.get(i - 1).what == Recording.Do.TYPE && Recording.finds(rec.steps.get(i - 1).spot) && c.front.equals(s.spot.app)) { searched = true; hands.log("enter, to search"); hands.enter(); since = now; print = 0; later(900, this::look); return true; }
        // Opened where the app was left, and that's another page now: from its first page then.
        if (i > 0 && !freshTried && waited > 5000) {
            Recording.Step o = rec.steps.get(i - 1);
            if (o.what == Recording.Do.OPEN && !o.fresh) { freshTried = true; hands.log("from the first page"); hands.open(o.app, true); since = now; print = 0; later(900, this::look); return true; }
            if (o.what == Recording.Do.SHADE) { freshTried = true; hands.shade(true); later(900, this::look); return true; }
        }
        // An advert, or a question nobody asked for.
        if (adverts < 3 && (covered ? waited > 900 : waited > 3500 && scrolls == 0)) {
            Scene.Thing x = c.away();
            int[] p = x == null ? null : c.touch(x, 0.5f, 0.5f);
            if (p != null) { adverts++; hands.log("something in the way: " + c.name(x)); hands.touch(Recording.Do.TAP, p[0], p[1], 0); print = 0; later(700, this::look); return true; }
        }
        boolean here = c.front.equals(s.spot.app);
        if (search == null && here && waited > (similar ? 2500 : 6000) && !s.spot.box && scrollable(c)) {          // further down than it was then
            search = new Recording.Step(Recording.Do.SCROLL);
            search.way = "down";
            mostScrolls = 6;
        }
        if (search != null && here && (scrolls > 0 || waited > 900)) {
            if (now - scrolledAt < 600) return false;
            still = scrolledAt > 0 && c.print() == lastBefore ? still + 1 : 0;
            if (scrolls < mostScrolls && still < 2) {
                scrolls++;
                scrolledAt = now;
                lastBefore = c.print();
                found = null;
                hands.scroll(f != null ? c.scroller(f.thing) : list(c, search), search.way);
                since = Math.max(since, now - 1000);
                later(650, this::look);
                return true;
            }
            if (!up) {                                    // it may be further up, too
                up = true;
                Recording.Step r = new Recording.Step(Recording.Do.SCROLL);
                r.way = search.way.equals("down") ? "up" : "down";
                r.spot = search.spot;
                search = r;
                mostScrolls = 2 * scrolls + 3;
                still = 0;
                loose = similar;                          // the very one wasn't there, so on the way back what's called like it will do
                return false;
            }
            cannot(s, f != null);
            return true;
        }
        if (waited > limit) { cannot(s, f != null); return true; }
        return false;
    }

    private long lastBefore;

    private static boolean scrollable(Scene c) { for (Scene.Thing t : c.all) if (t.scroll && t.app.equals(c.front) && t.height() > 0.3 * c.height) return true; return false; }

    private void cannot(Recording.Step s, boolean covered) {
        hands.log("cannot do step " + (i + 1) + (covered ? ", something lies over it" : ", it isn't there"));
        if (s.spot != null) { Scene c = hands.scene(); hands.log("in " + c.front + ": " + c.near(s.spot)); }
        waits = true;
        final int at = i;
        later(YOURS, () -> { if (waits && i == at) end(false, "“" + rec.name + "” stopped at step " + (at + 1) + " of " + rec.steps.size()); });
        say((s.spot == null ? "That text isn't there" : (covered ? "Something covers " : "I can't find ") + s.spot.called() + (s.spot.beside().isEmpty() ? "" : " next to “" + s.spot.beside() + "”")) + ". Do that step yourself and say “go on”, or say “stop”");
    }

    private void which(Recording.Step s, Scene c, Scene.Found f) {
        boolean next = !s.spot.mark.isEmpty() && !f.is.equals(c.name(f.thing));
        String a = (next ? s.spot.called() + " next to “" + Spot.cut(f.is, 40) : "“" + Spot.cut(c.name(f.thing), 40)) + "”", b = f.other == null ? "" : c.name(f.other);
        sure = true;                                      // asked once
        final int at = i;
        hands.ask("Is it " + a + "?", b.isEmpty() || b.equals(c.name(f.thing)) ? "I can't find “" + Spot.cut(f.was.replaceAll("\\|.*", ""), 40) + "”" : "There's “" + Spot.cut(b, 40) + "”, too", "Yes", () -> { if (on && i == at) { since = hands.now(); later(200, this::look); } }, () -> {
            if (!on || i != at) return;
            if (search == null) { cannot(s, false); return; }
            refused = true;                               // it may still come
            sure = loose = similar = false;
            since = hands.now();
            later(200, this::look);
        });
    }

    // ------------------------------------------------------------------ doing it

    private void press(Recording.Step s, Scene c, Scene.Thing t, int[] p) {
        if (s.what == Recording.Do.TYPE) { write(s, c, t); return; }
        String label = t == null ? "" : c.name(t), what = Recording.reaches(label, t == null ? "" : t.id);
        if (t != null && s.spot.on >= 0 && t.check && t.on == (s.spot.on == 1)) { hands.log("already so"); done(0); return; }
        if (t != null && t.off && hands.now() - since < 6000) { later(LOOK, this::look); return; }                 // greyed out until something has loaded
        Runnable go = () -> { if (!on) return; long before = c.print(); hands.touch(s.what, p[0], p[1], s.ms); done(before); };
        boolean harmless = what.isEmpty() && (t == null || Guard.press(label, t.id) == Guard.Say.GO);
        if (!harmless && hands.held(what.isEmpty() ? "press" : what.equals("money") ? "order" : what, "“" + label + "” in a recording")) { done(0); return; }
        if (what.isEmpty()) { go.run(); return; }
        final int at = i;
        Runnable again = () -> { if (on && i == at) again(s, go); };
        if (what.equals("money")) {
            if (!rec.asks) { go.run(); return; }
            hands.ask("Go ahead and order?", "The button says “" + Spot.cut(label, 60) + "”", "Yes", again, () -> { if (on) end(false, "Not ordered. It's ready on the screen"); });
            return;
        }
        String text = written();
        if (what.equals("send") && !text.isEmpty() && !there(c, text)) { say("The text isn't there, so I didn't send anything"); cannot(s, false); return; }
        hands.countdown(what.equals("call") ? "Calling" : text.isEmpty() ? "Sending" : "Sending “" + Spot.cut(text, 40) + "”", again);
    }

    /** After a question or a countdown: the button may have moved, or the page may be another one. */
    private void again(Recording.Step s, Runnable go) {
        Scene c = hands.scene();
        Scene.Found f = c.find(s.spot);
        int[] p = f == null ? null : c.touch(f.thing, s.spot.px, s.spot.py);
        if (p == null) { cannot(s, f != null); return; }
        long b = c.print();
        hands.touch(s.what, p[0], p[1], s.ms);
        done(b);
    }

    /** What was typed last before this step, if nothing was sent since. */
    private String written() {
        for (int k = i - 1; k >= 0 && k >= i - 3; k--) {
            Recording.Step s = rec.steps.get(k);
            if (s.what == Recording.Do.TYPE) return s.text;
            if (s.what == Recording.Do.ENTER || s.what == Recording.Do.OPEN) return "";
        }
        return "";
    }

    private static String letters(String s) { return s.replaceAll("[\\s\\u200B-\\u200F\\u2060\\uFEFF]+", ""); }

    private static boolean there(Scene c, String text) {
        boolean any = false;
        for (Scene.Thing t : c.all) if (t.box) { any = true; if (letters(t.text).equals(letters(text))) return true; }
        return !any;
    }

    private void write(Recording.Step s, Scene c, Scene.Thing box) {
        long b = c.print();
        if (letters(box.text).equals(letters(s.text))) { done(b); return; }
        if (!hands.write(box, s.text)) { if (tried) { cannot(s, false); return; } tried = true; int[] p = c.touch(box, 0.5f, 0.5f); if (p != null) hands.touch(Recording.Do.TAP, p[0], p[1], 0); found = null; later(900, this::look); return; }
        later(350, () -> written(s, b, 0));
    }

    /** Whether the words have arrived in the box. */
    private void written(Recording.Step s, long before, int n) {
        if (there(hands.scene(), s.text)) { done(before); return; }
        if (n < 5) { later(300, () -> written(s, before, n + 1)); return; }
        if (!tried) { tried = true; found = null; look(); return; }
        cannot(s, false);
    }

    // ------------------------------------------------------------------ the person's turn

    private boolean typed;
    private long sinceTyped;
    private int length;

    private void yours(Recording.Step s) {
        waits = true;
        since = hands.now();
        typed = false;
        length = -1;
        boolean last = true;
        for (int k = i + 1; k < rec.steps.size(); k++) if (rec.steps.get(k).what != Recording.Do.HOME && rec.steps.get(k).what != Recording.Do.CLOSE) last = false;
        String what = s.what == Recording.Do.HAND ? s.text : Recorder.PAYMENT + (s.called.isEmpty() ? "this app" : s.called);
        if (last && what.startsWith(Recorder.PAYMENT)) { end(true, "“" + rec.name + "” is done up to the payment. The rest is yours"); return; }
        say("Your turn: " + what + ". I go on when that's done, or when you say “go on”");
        later(700, this::isDone);
    }

    /** Waits for what comes after the person's own step. */
    private void isDone() {
        if (!waits) return;
        Recording.Step s = step();
        long now = hands.now();
        if (now - since > 2 * YOURS) { end(false, "“" + rec.name + "” stopped, because nothing happened for a while"); return; }
        Scene c = hands.scene();
        Recording.Step n = i + 1 < rec.steps.size() ? rec.steps.get(i + 1) : null;
        if (s.what == Recording.Do.HAND && s.text.equals(Recorder.PASSWORD)) {
            int l = 0;
            for (Scene.Thing t : c.all) if (t.box && t.secret) l = Math.max(l, t.text.length());
            if (l != length) { typed = l > 0 && length >= 0; length = l; sinceTyped = now; }
            if (typed && now - sinceTyped > 3000) { goOn(); return; }
        } else if (n != null && n.spot != null && !hands.offLimits(c.front) && c.front.equals(n.spot.app)) {
            Scene.Found f = c.find(n.spot);
            if (f != null && f.sure && found != null && f.thing.same(found)) { goOn(); return; }
            found = f == null ? null : f.thing;
        }
        later(700, this::isDone);
    }

    /** "Go on": the person did this step. */
    void goOn() {
        if (!on || !waits) return;
        waits = false;
        run++;
        i++;
        search = null;
        before = 0;
        patience = 0;
        later(200, this::next);
    }

    /** "Try again": the step it's stuck at. */
    void again() {
        if (!on || !waits) return;
        waits = false;
        run++;
        before = 0;
        patience = 0;
        later(200, this::next);
    }

    /** What to show again when somebody says something else in between. */
    String words() { return lastSaid; }
}
