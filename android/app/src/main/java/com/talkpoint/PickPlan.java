package com.talkpoint;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Selects several things the way a hand does it: the first one is held, the others are tapped one after the other. Then the
 * app's own buttons do the rest: forward, share, copy, star, save, delete.
 *
 * A tap can come late, get lost, or only close the little bar with emojis, and a tap on something that's selected already
 * unselects it. So after every tap it looks at what the app says: how many are selected, or how the one that was tapped is
 * marked. Only then comes the next. When things don't add up, it unselects everything and begins again, and when that doesn't
 * help it says so. Nothing is sent, shared with somebody or deleted without a question first.
 *
 * [feature: select several] Plain Java, so it can be tested on a computer with made-up apps that behave badly. Picker is its
 * eyes and hands.
 */
final class PickPlan {

    interface Hands {
        Scene page();
        long now();
        /** Nothing of it comes any more once everything was stopped. */
        void later(long ms, Runnable r);
        LocalDate today();
        /** Holds it: the way Android offers that, or with finger like a finger at that place. */
        void hold(Scene.Thing t, int x, int y, boolean finger);
        void tap(int x, int y);
        void press(Scene.Thing t);
        /** What's in the list moves by about this many dots, down when it's more than 0. */
        void move(Scene.Thing list, int dots);
        void back();
        void write(Scene.Thing box, String text);
        /** Opens a chat. The name it's saved under when that's a contact, "" when WhatsApp only opens at its first page, null when there's no WhatsApp. */
        String chat(String name);
        boolean gallery();
        /** Rectangles of pictures that Android doesn't list, found by looking at the screen. None when that isn't possible. */
        void pictures(Consumer<List<int[]>> then);
        /** Where the length of a video, such as "0:15", stands on the screen, found by reading the picture of it. None when that isn't possible. */
        default void lengths(Consumer<List<int[]>> then) { then.accept(new ArrayList<>()); }
        double fits(String name, String label);
        /** Why this app is off limits, or null. */
        String offLimits(String app);
        /** The phone's own lock for single apps. It lies over the app that was opened and waits for a finger or a PIN. */
        default boolean appLock(String app) { return false; }
        /** The phone's home screen. Icons aren't photos. */
        default boolean home(String app) { return false; }
        /** The phone's app for SMS. Nothing goes that way unless it was asked for by that name. */
        default boolean sms(String app) { return false; }
        void say(String words);
        void ask(String title, String detail, String yes, Runnable go, Runnable no);
        boolean held(String what, String detail);
        void log(String words);
        void ended(boolean ok, String words);
    }

    /** SLOW: how long a tap may take to show. */
    private static final long SLOW = 2400, EVERY = 110, HOLDS = 2800, LONGEST = 120_000, UNLOCK = 45_000;
    static final String NO_PICTURES = "I can't see single pictures here. Say “look at the screen”";

    static boolean DEBUG;
    private final Hands h;
    private int run;                                        // goes up with every start and stop, so nothing old goes on
    private boolean busy;
    private long begun;

    // what was asked
    private String what = "items", end = "", verb = "", from = "";
    private int want;                                       // this many in all
    private boolean every;                                  // all there are, with the app's own button for that
    private boolean whole;                                  // all there are, one by one, so from the beginning of the list
    private List<String> names = new ArrayList<>();
    private Runnable then;                                  // ultra mode goes on with these instead of the last words
    private Consumer<String> otherwise;

    // what's known of the page
    private String app = "";
    private boolean chat, down, guessed, opened;            // down: counted from the top of the page downwards
    private List<int[]> rects;                              // pictures that were only found by looking
    private final List<PickPage.Item> chain = new ArrayList<>();     // the list as far as it's known, from the first that was wanted
    private PickPage.Item start;                            // begin with this one, even when newer ones have come

    // what's selected
    private int picked;                                     // so many of the chain
    private int upto, last = -1;                            // the chain has been dealt with up to here; the number in it of the last selected one
    private int total;                                      // what the app should say: an album can count as several
    private List<PickPage.Count> numbers = new ArrayList<>();        // where the app writes how many
    private Set<String> sign = new HashSet<>();             // how it marks what's selected
    private boolean blind;                                  // it does neither
    private int windows;                                    // how many there were before anything was held
    private boolean few;                                    // there are fewer than wanted, because
    private String why = "";

    // on the way
    private int overs, moved, backs, probes, ends, tabs, covers, mends, aways;
    private boolean travelled;                              // the page isn't where the first one was held any more
    private int limit = Integer.MAX_VALUE;                  // place() may not put the page further along than this, because a tap showed so
    private boolean unsure;                                 // the page fits in more than one place
    private List<PickPage.Item> earlier;                    // the chain as it was before that, until a tap has shown that it's the right one
    private int movedBefore;
    private boolean late;                                   // a tap had to be done twice, so one of them may still come
    private final List<String> chosen = new ArrayList<>();
    private long whoUntil;                                  // "Who should get them?"
    private String titled = "", about = "";                 // whose chat it is; and which ones, for the question before they go
    private long lockedAt;                                  // since when the app has been waiting for the person's finger

    PickPlan(Hands h) { this.h = h; }

    boolean busy() { return busy; }
    /** Who gets them was asked, and the next name is the answer. */
    boolean asksWho() { return !busy && whoUntil > h.now(); }

    /** Whatever is under way ends here. What was selected stays as it is. */
    void stop() { run++; busy = false; whoUntil = 0; }

    // ------------------------------------------------------------------ waiting for the page

    private PickPage look() {
        PickPage p = new PickPage(h.page(), what, chat, h.today());
        if (rects != null) p.found(rects);
        else if (lengths != null && what.equals("videos") && p.print() == lengthsFor) p.lengths(lengths);
        else if (!chat && !p.chat && what.matches("photos|videos")) { if (!tells && p.tellsVideos()) tells = true; if (tells) p.sure(); }
        return p;
    }

    private List<int[]> lengths;                             // what was read in the pictures of that page
    private long lengthsFor;
    private boolean tells, unreadable;                       // Android says itself which are videos. Nothing can be read
    private int readings;

    /** Videos are wanted, and nothing on this page says that it's one. In some galleries only the picture itself does, with its length in the corner. */
    private boolean unread(PickPage p) {
        if (!what.equals("videos") || chat || p.chat || rects != null || tells || unreadable || p.items().isEmpty()) return false;
        if (lengths != null && p.print() == lengthsFor) return false;
        if (p.tellsVideos()) { tells = true; return false; }
        return true;
    }

    private void read(PickPage p, Consumer<PickPage> then) {
        final int mine = run;
        final long page = p.print();
        if (readings++ == 0) h.log("nothing says which are videos, so the pictures are read: " + p.describe());
        h.lengths(found -> {
            if (mine != run || !busy) return;
            if (found == null || readings > 60) unreadable = true;
            lengths = found == null ? new ArrayList<>() : found;
            lengthsFor = page;
            then.accept(look());
        });
    }

    /** Looks again and again until it's so, for as long as that may take. */
    private void when(long first, long ms, Predicate<PickPage> is, Consumer<PickPage> then, Consumer<PickPage> otherwise) {
        final int mine = run;
        final long end = h.now() + ms;
        h.later(first, new Runnable() {
            private long until = end;
            @Override public void run() {
                if (mine != PickPlan.this.run || !busy) return;
                PickPage p = look();
                if (h.appLock(p.c.front) || p.locked()) { if (waits()) h.later(EVERY, this); return; }
                if (lockedAt > 0) { begun += h.now() - lockedAt; lockedAt = 0; until = h.now() + ms; h.log("unlocked"); }
                String off = h.offLimits(p.c.front);
                if (off != null) { h.log("off limits: " + p.c.front); fail(off); return; }
                if (h.now() - begun > LONGEST) { fail("That took too long, so I stopped" + (total > 0 ? ". " + total + (total == 1 ? " is" : " are") + " selected" : "")); return; }
                if (is.test(p)) then.accept(p); else if (h.now() >= until) otherwise.accept(p); else h.later(EVERY, this);
            }
        });
    }

    /** The app is locked, by the phone or by itself, and only the person can open it. False when it has waited long enough. */
    private boolean waits() {
        if (lockedAt == 0) { lockedAt = h.now(); h.log("locked"); h.say("It's locked. Put your finger on it, and I'll go on"); }
        if (h.now() - lockedAt < UNLOCK) return true;
        lockedAt = 0;
        fail("It's still locked, so I stopped");
        return false;
    }

    private void later(long ms, Runnable r) { final int mine = run; h.later(ms, () -> { if (mine == run && busy) r.run(); }); }

    /** Until nothing on the page moves any more. */
    private void still(long first, long most, Consumer<PickPage> then) {
        final long[] was = {0, 0};
        when(first, most, p -> { long now = p.print(); boolean same = was[1] > 0 && was[0] == now; was[0] = now; was[1]++; return same; }, then, then);
    }

    // ------------------------------------------------------------------ beginning and ending

    /** who: the names, already looked up. */
    void start(OneShot o, List<String> who) {
        fresh();
        names = new ArrayList<>(who);
        PickPage p = look();
        // "Open the gallery and select …", and the phone wants a finger first.
        if (h.appLock(p.c.front) || p.locked()) { when(0, 1500, q -> !q.items().isEmpty(), q -> begin(o), q -> begin(o)); return; }
        begin(o);
    }

    private void begin(OneShot o) {
        PickPage p = look();
        String off = h.offLimits(p.c.front);
        if (off != null) { fail(off); return; }
        if (o.app.equals("clear")) {
            if (!selecting(p)) { finish(true, "Nothing is selected"); return; }
            unselect(p, 0, () -> { none(); finish(true, "Nothing is selected now"); });
            return;
        }
        if (o.app.equals("more") || o.app.equals("less")) { further(o, p); return; }
        verb = o.app.equals("select") ? "" : o.app;
        if (o.text.equals("them")) { them(p); return; }
        forget();
        what = o.text;
        want = o.n;
        end = o.end;
        from = "";
        if (want > PickSay.MOST) { fail("I can select up to " + PickSay.MOST + " at once"); return; }
        boolean gallery = o.from.equals("gallery");
        if (!o.from.isEmpty() && !gallery) { openChat(o.from, this::pick); return; }
        p = look();
        if (h.home(p.c.front)) { if (what.matches("photos|videos")) pictures(p, true); else fail(what.equals("messages") ? "There's no chat open. Open one first" : "I can't see anything to select here"); return; }
        if (what.equals("messages") && !p.chat) { fail("There's no chat open. Open one first, or say “" + (verb.isEmpty() ? "select" : verb) + " the last " + PickSay.count(Math.max(1, want), what) + " in” and its name"); return; }
        if (what.matches("photos|videos") && (p.items().isEmpty() || p.chat && (gallery || !p.any()))) { pictures(p, gallery || end.equals("latest") || !names.isEmpty()); return; }
        pick(p);
    }

    /** For ultra mode: the newest so many messages of a chat go to somebody. begin: the first of them, when they were read before. */
    void forward(String chatName, int n, List<String> who, PickPage.Item begin, Runnable ok, Consumer<String> no) {
        fresh();
        forget();
        then = ok;
        otherwise = no;
        what = "messages";
        want = n;
        end = "latest";
        verb = "forward";
        names = new ArrayList<>(who);
        start = begin;
        openChat(chatName, this::pick);
    }

    private void fresh() {
        run++;
        busy = true;
        begun = h.now();
        then = null;
        otherwise = null;
        verb = why = "";
        every = whole = few = late = tells = unreadable = false;
        lengths = null;
        readings = 0;
        overs = backs = probes = ends = tabs = covers = mends = aways = 0;
        whoUntil = lockedAt = 0;
        chosen.clear();
        names = new ArrayList<>();
    }

    private void forget() {
        chain.clear();
        start = null;
        rects = null;
        chat = down = guessed = opened = false;
        end = app = "";
        nothing();
    }

    private void nothing() {
        picked = total = moved = upto = 0;
        travelled = false;
        last = -1;
        numbers = new ArrayList<>();
        sign = new HashSet<>();
        blind = false;
        limit = Integer.MAX_VALUE;
        earlier = null;
    }

    private void none() { picked = total = upto = 0; last = -1; }

    private void finish(boolean good, String words) {
        busy = false;
        run++;
        Runnable ok = then;
        Consumer<String> no = otherwise;
        then = null;
        otherwise = null;
        h.log((good ? "done" : "ended") + ", " + picked + " selected");
        if (good && ok != null) { ok.run(); return; }
        if (!good && no != null) { no.accept(words); return; }
        h.ended(good, words);
    }

    private void fail(String words) { finish(false, words); }

    // ------------------------------------------------------------------ getting there

    private void openChat(String name, Consumer<PickPage> then) {
        PickPage p = look();
        from = name;
        final String plain = name.replaceFirst("(?i) group$", "");
        if (p.chat && !p.title().isEmpty() && h.fits(plain, p.title()) >= 0.75) { from = p.title(); then.accept(p); return; }       // it's open already
        final String saved = h.chat(name);
        if (saved == null) { fail("WhatsApp isn't installed"); return; }
        h.say("Opening " + (saved.isEmpty() ? name : saved) + "…");
        chat = false;
        Consumer<PickPage> there = q -> { if (!q.title().isEmpty()) from = q.title(); still(500, 2500, then); };
        if (!saved.isEmpty()) {
            from = saved;
            when(700, 9000, q -> q.chat && (q.title().isEmpty() || h.fits(saved, q.title()) >= 0.6), there, q -> fail("Couldn't open the chat with " + saved));
            return;
        }
        // A group, or somebody who isn't in the contacts: WhatsApp's own search.
        when(700, 8000, q -> !q.chat && q.key("search") != null, q -> {
            h.press(q.key("search"));
            when(300, 4000, r -> r.box() != null, r -> {
                h.write(r.box(), plain);
                later(900, () -> when(0, 5000, s -> s.person(plain, h::fits) != null, s -> {
                    h.press(s.person(plain, h::fits));
                    when(400, 6000, t -> t.chat && (t.title().isEmpty() || h.fits(plain, t.title()) >= 0.6), there, t -> fail("Couldn't open the chat “" + name + "”"));
                }, s -> fail("There's no chat called “" + name + "”")));
            }, r -> fail("Couldn't use WhatsApp's search"));
        }, q -> fail("Couldn't find WhatsApp's search"));
    }

    /** No pictures on the page. go: open the gallery for them. */
    private void pictures(PickPage p, boolean go) {
        if (!opened && go && (h.home(p.c.front) || !(p.albums && !p.chat))) {
            if (!h.gallery()) { fail("I can't open a gallery on this phone"); return; }
            h.say("Opening the gallery…");
            opened = true;
            chat = false;
            when(900, 7000, q -> !q.chat && (!q.items().isEmpty() || q.albums), q -> still(300, 2500, r -> { if (r.items().isEmpty()) pictures(r, true); else pick(r); }), q -> pictures(q, true));
            return;
        }
        // It opened with the albums, or something else is on show.
        Scene.Thing tab = p.chat ? null : p.photosTab();
        if (tab != null && tabs++ < 1) {
            h.press(tab);
            when(500, 4000, q -> !q.items().isEmpty(), q -> still(300, 2500, this::pick), q -> pictures(q, go));
            return;
        }
        String one = what.substring(0, what.length() - 1);
        if (p.albums) { fail("These are albums. Open one first"); return; }
        if (p.chat || !opened) { fail(p.chat ? "I see no " + what + " in this chat" : "There are no " + what + " here. Say “select the latest " + one + "” to open the gallery"); return; }
        h.log("no pictures listed: " + p.describe());
        final int mine = run;
        h.pictures(found -> {
            if (mine != run || !busy) return;
            if (found == null || found.isEmpty()) { fail(NO_PICTURES); return; }
            rects = found;
            h.log(found.size() + " pictures found by looking");
            pick(look());
        });
    }

    // ------------------------------------------------------------------ which ones

    /** From the end they're counted from. */
    private List<PickPage.Item> order(PickPage p) {
        List<PickPage.Item> l = new ArrayList<>(p.items());
        if (!down) Collections.reverse(l);
        return l;
    }

    private void pick(PickPage p) {
        if (p.items().isEmpty() || chat && !p.any()) { h.log("nothing to select: " + p.describe()); fail(p.chat ? "There's no message to see here" : "I can't see anything to select here"); return; }
        if (selecting(p)) { app = p.c.front; unselect(p, 0, () -> still(200, 1500, q -> { nothing(); pick(q); })); return; }
        if (unread(p)) { read(p, this::pick); return; }
        chat = p.chat;
        app = p.c.front;
        titled = chat ? p.title() : "";
        if (what.equals("items")) what = chat ? "messages" : p.grid ? "photos" : "items";
        final boolean here = end.equals("here");
        if (here) {                                          // "select the videos": those that can be seen now
            int n = 0;
            for (PickPage.Item i : p.items()) if (!i.skip && i.x >= 0 && !i.head && !i.tail) n++;
            if (n == 0) { h.log("none on this page: " + p.describe()); fail("I see no " + what + " on this page. Say “select the latest 5 " + what + "” and I'll look for them"); return; }
            want = Math.min(n, PickSay.MOST);
            end = "";
        }
        boolean latest = end.equals("latest"), less = p.canLess(), more = p.canMore();
        int newest = p.newest();
        guessed = false;
        if (end.equals("first") || here && !chat) down = true;
        else if (chat) down = false;
        else if (newest == PickPage.NO_ORDER) {
            if (latest) { fail("These aren't sorted by date, so I can't tell which are the newest. Say “select the first " + PickSay.count(Math.max(1, want), what) + "” instead"); return; }
            down = true;
        } else if (newest != PickPage.UNKNOWN) down = newest == PickPage.TOP;
        else if (what.matches("chats|mails")) down = true;
        else if (less != more) { down = more; guessed = !opened && !p.fresh(more); }              // a page opens at its newest end
        else { down = true; guessed = less || !p.fresh(true) || p.items().size() > 1; }
        guessed &= latest;
        h.log("page " + app + (chat ? " chat " : p.grid ? " grid " : " rows ") + p.items().size() + " " + what + (down ? " from the top" : " from the bottom") + (guessed ? ", guessed" : "") + ", newest=" + newest + " less=" + less + " more=" + more + " want=" + want + " " + end);
        // The app's own "select all" would take the photos among the videos as well, so then they're taken one by one.
        boolean mixed = false;
        for (PickPage.Item i : p.items()) mixed |= i.skip;
        whole = want == 0 && (what.equals("videos") || mixed) && !chat;
        if (whole) want = PickSay.MOST;
        if (want == 0) { every = true; want = 1; }
        h.say(every ? "Selecting all…" : want == 1 ? "Selecting it…" : "Selecting " + want + "…");
        if (latest || whole) newestEnd(p, 0); else first(p, 0);
    }

    /** The list goes on that way, or doesn't say whether it does. */
    private boolean goesOn(PickPage p, boolean toMore) { return p.list != null && rects == null && ((toMore ? p.canMore() : p.canLess()) || p.list.scroll && !p.canLess() && !p.canMore()); }

    /** The newest ones may be further on, when somebody has read back. */
    private void newestEnd(PickPage p, int tries) {
        Scene.Thing key = chat ? p.key("end") : tries == 3 ? p.photosTab() : null;               // that tab goes back to the newest
        if (key != null && tries < 10) { h.press(key); still(600, 2500, q -> newestEnd(q, tries + 1)); return; }
        if (!goesOn(p, !down)) { first(p, 0); return; }
        if (tries > 40 && whole) { first(p, 0); return; }                                          // all from here on, then
        if (tries > 40) { fail("The newest ones are too far away. Scroll there first"); return; }
        final long was = p.print();
        h.move(p.list, (down ? 7 : -7) * p.list.height() / 10);
        still(380, 1800, q -> { if (q.print() == was) first(q, 0); else newestEnd(q, tries + 1); });
    }

    // ------------------------------------------------------------------ the first one is held

    private void first(PickPage p, int tries) {
        if (unread(p)) { read(p, q -> first(q, tries)); return; }
        List<PickPage.Item> l = order(p);
        int s = 0;
        if (start != null) { while (s < l.size() && !l.get(s).same(start)) s++; if (s == l.size()) s = 0; }
        else while (s < l.size() && (l.get(s).skip || !end.equals("latest") && (l.get(s).x < 0 || l.get(s).head && !chat || l.get(s).tail))) s++;       // the first that's wholly to be seen
        if ((s == l.size() || s > 0 && far(p, l.get(s))) && !l.isEmpty() && goesOn(p, down) && ends < 30) {                       // only videos so far, and photos are wanted
            ends++;
            final long was = p.print();
            h.move(p.list, (down ? -6 : 6) * p.list.height() / 10);
            still(450, 2000, q -> { if (q.print() == was) ends = 99; first(q, tries); });
            return;
        }
        ends = 0;
        if (s == l.size() || l.get(s).x < 0) {
            if (tries < 3) { still(500, 1500, q -> first(q, tries + 1)); return; }                 // something may only lie over it for a moment
            h.log("the first one can't be touched: " + p.describe());
            fail(s == l.size() ? what.equals("videos") && rects == null ? "I found no videos here. Open the gallery's own Videos album, then say “select the latest 5”" : "I can't see any " + what + " here" : "Something lies over the first one, so nothing is selected");
            return;
        }
        nothing();
        chain.clear();
        chain.addAll(l.subList(s, l.size()));
        hold(p, l.get(s), 0);
    }

    private PickPage.Item find(PickPage q, PickPage.Item it, int most) {
        PickPage.Item best = null;
        for (PickPage.Item x : q.items()) if (x.same(it) && Math.abs(x.top - it.top) <= most && (chat || Math.abs(x.left - it.left) <= 12) && (best == null || Math.abs(x.top - it.top) < Math.abs(best.top - it.top))) best = x;
        return best;
    }

    private void hold(PickPage p, PickPage.Item it, int tries) {
        final int[] at = tries < 2 ? new int[] {it.x, it.y} : p.another(it, 0);
        final long since = h.now();
        windows = p.windows();
        h.log("holding the first, try " + (tries + 1));
        h.hold(it.t, at[0], at[1], tries > 0 || it.t == null);
        when(220, HOLDS, q -> began(p, it, q, at, h.now() - since > 1200), q -> later(150, () -> { PickPage r = look(); if (gone(r)) { away("Holding it opened something else, so nothing is selected"); return; } began(p, it, r, at, true); held(p, it, r, at); }), q -> {
            if (gone(q)) { away("Holding it opened something else, so nothing is selected"); return; }
            PickPage.Item now = find(q, it, 40);
            if (tries < 2 && now != null && now.x >= 0) { hold(q, now, tries + 1); return; }
            if (tries < 2 && overs < 4) { overs++; first(q, 0); return; }                          // it moved away, so it wasn't held
            h.log("holding does nothing: " + q.describe());
            fail("This app doesn't let me select anything here");
        });
    }

    /** The page with what's to be selected isn't there any more. */
    private boolean gone(PickPage q) { return !q.c.front.equals(app) || q.items().isEmpty() && rects == null || q.people() || other(q); }

    /** Somebody else's chat has come up, after a tap on a notification for example. While things are selected, WhatsApp shows no name. */
    private boolean other(PickPage q) { return chat && !titled.isEmpty() && !q.title().isEmpty() && !q.title().equals(titled); }

    private void away(String words) {
        if (look().c.front.equals(app)) h.back();
        none();
        fail(words);
    }

    /** What the app shows now that it didn't show before: a number, a mark on the one that was held, its buttons, or a menu. */
    private boolean began(PickPage was, PickPage.Item it, PickPage q, int[] at, boolean enough) {
        List<PickPage.Count> had = was.counts(), found = new ArrayList<>();
        for (PickPage.Count k : q.counts()) { boolean old = false; for (PickPage.Count o : had) old |= o.same(k) && o.n == k.n; if (!old) found.add(k); }
        Set<String> marks = new HashSet<>();
        PickPage.Item now = it.t == null ? null : q.under(at[0], at[1]);
        if (now != null) {
            marks.addAll(q.marks(now));
            marks.removeAll(was.marks(it));
            for (PickPage.Item o : q.items()) if (o != now) marks.removeAll(q.marks(o));
        }
        if (found.isEmpty() && marks.isEmpty() && !(enough && !gone(q) && (q.bar() && !was.bar() || q.menu() && !was.menu()))) return false;
        numbers = found;
        sign = marks;
        return true;
    }

    private void held(PickPage was, PickPage.Item it, PickPage q, int[] at) {
        if (numbers.isEmpty() && sign.isEmpty()) {
            if (!q.bar() && q.menu()) { menu(q, it); return; }
            blind = true;                                    // only its buttons came, so it doesn't say how many
        }
        PickPage.Item now = q.under(at[0], at[1]);
        picked = upto = 1;
        last = 0;
        total = numbers.isEmpty() ? 1 : number(q);
        if (rects == null && (now == null || !now.same(it))) { over(q, "the page moved while the first was held"); return; }
        h.log("selecting: " + (numbers.isEmpty() ? "no number" : "number " + numbers) + (sign.isEmpty() ? ", no marks" : ", marks " + sign) + (blind ? ", blind" : ""));
        if (total > want && want > 1) { final int n = total; unselect(q, 0, () -> { none(); fail("The newest one counts as " + n + ", and that's more than " + want + ". Nothing is selected"); }); return; }
        if (total <= 0) { picked = total = upto = 0; last = -1; }                                  // "Select items": nothing is selected yet, only the state has begun
        if (!chat || total >= want) { next(q); return; }
        // Chat apps put a little bar with emojis next to a message that's held, and a finger on that would send one. A touch on
        // the number at the top closes it, and does nothing else. It may only come up now, so this waits for it.
        PickPage.Count calm = null;
        for (PickPage.Count k : q.counts()) for (PickPage.Count n : numbers) if (n.same(k) && k.still) calm = k;
        final int[] spot = calm == null ? null : new int[] {calm.x, calm.y};
        later(450, () -> { if (spot != null) h.tap(spot[0], spot[1]); still(spot != null ? 260 : 100, 1500, this::next); });
    }

    /** It shows a menu for the one that was held. Some have "Select" in it. */
    private void menu(PickPage q, PickPage.Item it) {
        Scene.Thing several = q.key("several");
        if (several != null && tabs++ < 2) {
            h.press(several);
            when(300, HOLDS, r -> { PickPage.Item now = find(r, it, 4000); return now != null && now.x >= 0 && began(q, it, r, new int[] {now.x, now.y}, false); }, r -> { PickPage.Item now = find(r, it, 4000); held(q, now, r, new int[] {now.x, now.y}); },
                    r -> fail("This app doesn't let me select several here"));
            return;
        }
        picked = total = upto = 1;
        last = 0;
        if (want == 1 && !every) {
            if (!verb.isEmpty()) { act(q); return; }
            finish(true, "The app shows its menu for it. Say “tap” and what you want");
            return;
        }
        none();
        h.back();
        fail("This app shows a menu for the one that's held, so I can't select several here");
    }

    // ------------------------------------------------------------------ what's selected now

    /** What the app writes, or -1 when it writes nothing. */
    private int number(PickPage p) { for (int n : numbers(p)) if (n >= 0) return n; return -1; }

    /** The same for every place where it may be written, as long as it isn't sure which one it is. */
    private int[] numbers(PickPage p) {
        int[] out = new int[numbers.size()];
        List<PickPage.Count> now = numbers.isEmpty() ? Collections.emptyList() : p.counts();
        for (int i = 0; i < out.length; i++) { out[i] = -1; for (PickPage.Count k : now) if (numbers.get(i).same(k)) { out[i] = k.n; break; } }
        return out;
    }

    /** How much that changed. */
    private static int by(int[] was, int[] now) { for (int i = 0; i < was.length && i < now.length; i++) if (was[i] >= 0 && now[i] >= 0 && was[i] != now[i]) return now[i] - was[i]; return 0; }
    private static boolean counted(int[] was, int[] now) { for (int i = 0; i < was.length && i < now.length; i++) if (was[i] >= 0 && now[i] >= 0) return true; return false; }

    private boolean on(PickPage p, PickPage.Item i) { if (sign.isEmpty() || i == null) return false; for (String m : p.marks(i)) if (sign.contains(m)) return true; return false; }

    /** Things are selected on this page, by whoever. */
    private boolean selecting(PickPage p) {
        if (p.people()) return false;
        List<PickPage.Count> l = p.counts();
        for (PickPage.Count k : l) { if (k.sure && k.n > 0) return true; for (PickPage.Count n : numbers) if (n.same(k) && k.n > 0) return true; }
        boolean bar = p.bar();
        if (bar && blind && picked > 0) return true;
        if (bar) for (PickPage.Count k : l) if (k.n > 0) return true;
        for (PickPage.Item i : p.items()) for (String m : p.marks(i)) if (sign.contains(m) || sign.isEmpty() && bar) return true;
        return false;
    }

    /** For "them" and "two more": is anything selected right now? */
    boolean anything() { try { PickPage p = new PickPage(h.page(), "items", false, h.today()); return h.offLimits(p.c.front) == null && selecting(p); } catch (RuntimeException e) { return false; } }

    // ------------------------------------------------------------------ one after the other

    /**
     * Where this page can be in the list as it's known, the likeliest first: the number in it of the page's first one. There's
     * more than one place when the same thing was written twenty times, or when pictures say nothing about themselves. After
     * scrolling, the one furthest along comes first then: the next tap can only hit one that's selected already, which shows,
     * and never leave one out.
     */
    private List<Integer> places(List<PickPage.Item> l) {
        List<Integer> out = new ArrayList<>(), shifts = new ArrayList<>(), weak = new ArrayList<>();
        for (int k = Math.min(limit, chain.size() - 1); k > -l.size(); k--) {
            int both = 0, low = Integer.MAX_VALUE, high = Integer.MIN_VALUE, places = 0;
            boolean fits = true;
            for (int i = Math.max(0, -k); i < l.size() && k + i < chain.size() && fits; i++) {
                PickPage.Item a = chain.get(k + i), b = l.get(i);
                both++;
                fits = a.same(b) && (chat || Math.abs(a.left - b.left) <= 12);
                if (a.at >= 0 && a.at == b.at) places++;
                int shift = b.moved(a);
                if (shift != Integer.MIN_VALUE) { low = Math.min(low, shift); high = Math.max(high, shift); }
            }
            if (!fits || both == 0 || low != Integer.MAX_VALUE && high - low > 24) continue;
            if (both > 1 && places == both) return Collections.singletonList(k);                    // the app's own numbers agree
            if (low == Integer.MAX_VALUE) { weak.add(k); continue; }                                // only ones at the edge
            int shift = (low + high) / 2;
            if (moved != 0 && (Integer.signum(shift) != Integer.signum(moved) || Math.abs(shift) > 1.6 * Math.abs(moved))) continue;
            int at = out.size();
            if (moved == 0) while (at > 0 && Math.abs(shifts.get(at - 1)) > Math.abs(shift)) at--;
            out.add(at, k);
            shifts.add(at, shift);
        }
        return out.isEmpty() ? weak : out;
    }

    /** Where this page is, by what's written on it and by the app's own marks. MIN_VALUE when it doesn't fit anywhere. */
    private int place(PickPage p, List<PickPage.Item> l) {
        List<Integer> k = places(l);
        unsure = sign.isEmpty() && k.size() > 1;
        if (!sign.isEmpty()) for (int x : k) if (wrong(p, l, x) == null) return x;
        return k.isEmpty() ? marked(p, l) : k.get(0);
    }

    /** By the app's own marks: the last marked one is the last that was tapped. MIN_VALUE when none is to be seen, or when they don't add up. */
    private int marked(PickPage p, List<PickPage.Item> l) {
        int first = -1, end = -1, n = 0;
        if (!sign.isEmpty() && last >= 0) for (int i = 0; i < l.size(); i++) if (on(p, l.get(i))) { if (first < 0) first = i; end = i; n++; }
        if (n == 0 || n > picked) return Integer.MIN_VALUE;
        for (int i = first; i < end; i++) if (!l.get(i).skip && !on(p, l.get(i))) return Integer.MIN_VALUE;
        return last - end;
    }

    private static List<PickPage.Item> copy(List<PickPage.Item> l) { List<PickPage.Item> out = new ArrayList<>(); for (PickPage.Item i : l) out.add(i.copy()); return out; }

    /** What this page tells about the list is added to what's known. */
    private void learn(List<PickPage.Item> l, int k) {
        int shift = 0;
        for (int i = 0; i < l.size(); i++) {
            int j = k + i;
            if (j < 0 || j >= chain.size() || l.get(i).moved(chain.get(j)) == Integer.MIN_VALUE) continue;
            shift = l.get(i).moved(chain.get(j));
            break;
        }
        if (shift != 0) for (PickPage.Item c : chain) { c.top += shift; c.bottom += shift; }
        for (int i = 0; i < l.size(); i++) {
            int j = k + i;
            if (j == chain.size()) chain.add(l.get(i));
            else if (j >= 0 && j < chain.size()) { PickPage.Item was = chain.get(j), is = l.get(i); if (is.time.isEmpty()) is.time = was.time; if (is.brief.isEmpty()) is.brief = was.brief; if (was.known && !is.known) { is.known = true; is.video = was.video; is.skip = was.skip; } if ((is.head || is.tail) && was.key.length() > is.key.length()) is.key = was.key; chain.set(j, is); }
        }
        moved = 0;
    }

    private void next(PickPage p) {
        if (total >= want) { enough(p); return; }
        if (gone(p)) { lost(p); return; }
        if (unread(p)) { read(p, this::next); return; }
        List<PickPage.Item> l = order(p);
        int k = place(p, l);
        if (k == Integer.MIN_VALUE) { astray(p); return; }
        if (unsure && moved != 0 && earlier == null) { earlier = copy(chain); movedBefore = moved; }
        learn(l, k);
        PickPage.Item off = wrong(p, l, k);
        if (off != null) { mend(p, off); return; }
        int i = upto - k;
        if (DEBUG) h.log("k=" + k + " upto=" + upto + " last=" + last + " i=" + i + " of " + l.size() + " chain=" + chain.size() + " moved=" + moved + " limit=" + limit);
        if (i < 0) { if (backs++ < 6) scroll(p, true); else over(p, "too far"); return; }
        boolean on = goesOn(p, down);
        while (i < l.size() && l.get(i).skip && !(on && far(p, l.get(i)))) upto = k + ++i;
        if (i < l.size() && !(on && !blind && far(p, l.get(i)))) {
            PickPage.Item it = l.get(i);
            if (it.x >= 0) { backs = covers = 0; tap(p, it, 0); return; }
            // The little bar with emojis lies over it. A touch on the number at the top does nothing but close it.
            if (covers++ < 3 && p.windows() > windows && !numbers.isEmpty() && numbers.get(0).y > 0) { h.tap(numbers.get(0).x, numbers.get(0).y); still(350, 1500, this::next); return; }
        }
        if (blind) { shorter(p, "I can only be sure of the ones on this page"); return; }
        if (rects != null) { shorter(p, "I can only see these"); return; }
        scroll(p, false);
    }

    /** One that should be marked and isn't, or the other way round: when a message comes in while a finger is on its way, it hits another one. */
    private PickPage.Item wrong(PickPage p, List<PickPage.Item> l, int k) {
        if (sign.isEmpty()) return null;
        for (int i = 0; i < l.size(); i++) { PickPage.Item x = l.get(i); if (!x.head && !x.tail && x.x >= 0 && on(p, x) != (k + i >= 0 && k + i <= last && !x.skip)) return x; }
        return null;
    }

    private void mend(PickPage p, PickPage.Item it) {
        final boolean was = on(p, it);
        final int[] at = {it.x, it.y}, before = numbers(p);
        h.log(was ? "one too many is marked" : "one has lost its mark");
        if (mends++ > 6) { over(p, "others are marked"); return; }
        h.tap(at[0], at[1]);
        when(120, SLOW, q -> { PickPage.Item u = q.under(at[0], at[1]); return !selecting(q) || u == null || !u.same(it) || on(q, u) != was && (!counted(before, numbers(q)) || by(before, numbers(q)) != 0); },
                q -> { if (!selecting(q)) lost(q); else later(late ? 700 : 120, () -> next(look())); }, q -> over(q, "it couldn't be put right"));
    }

    /** So near the edge the list goes on over that its mark, or whether it's a video, may not be to be seen. */
    private boolean far(PickPage p, PickPage.Item it) {
        if (p.list == null) return false;
        int edge = p.c.height * 3 / 100;
        if ((down ? it.tail : it.head) && !sign.isEmpty() && numbers.isEmpty()) return true;
        return down ? it.tail || it.y >= 0 && p.list.bottom - it.y < edge : it.head && (!chat || !what.equals("messages")) || it.y >= 0 && it.y - p.list.top < edge;
    }

    /** Different as soon as something has moved: also when it moved by whole rows and the pictures all look alike to Android. */
    private long marks(PickPage p) {
        long s = p.print();
        if (!sign.isEmpty()) for (PickPage.Item i : p.items()) s = s * 31 + (on(p, i) ? 1 : 0);
        return s;
    }

    /** On to the ones that don't fit on the page. Half a page at most, so that some that are known stay in sight. */
    private void scroll(PickPage p, boolean towardsFirst) {
        final boolean toMore = down != towardsFirst;
        if (!goesOn(p, toMore)) { if (towardsFirst) over(p, "can't go back"); else shorter(p, ""); return; }
        final long was = marks(p);
        final int dots = (toMore ? -1 : 1) * p.list.height() * (towardsFirst ? 25 : 45) / 100;
        h.move(p.list, dots);
        limit = Integer.MAX_VALUE;
        if (earlier != null) movedBefore += dots;
        still(450, 2000, q -> {
            if (gone(q)) { lost(q); return; }
            if (marks(q) != was) {
                final boolean old = lengths != null && lengthsFor == q.print();             // it moved by whole rows, so what was read in it isn't right any more
                if (old) lengths = null;
                ends = 0; moved = dots; travelled = true;
                next(old ? look() : q);
                return;
            }
            // It didn't move: the end, or older ones are still being fetched.
            Runnable stays = () -> { if (ends++ < 1) later(900, () -> scroll(look(), towardsFirst)); else if (towardsFirst) over(look(), "can't go back"); else shorter(look(), ""); };
            if (lengths == null || lengthsFor != q.print()) { stays.run(); return; }
            // Or it moved by whole rows, and only the pictures themselves can tell.
            final List<int[]> had = lengths;
            read(q, r -> { if (alike(had, lengths)) stays.run(); else { ends = 0; moved = dots; travelled = true; next(r); } });
        });
    }

    private static boolean alike(List<int[]> a, List<int[]> b) {
        if (a.size() != b.size()) return false;
        for (int[] x : a) { boolean there = false; for (int[] y : b) there |= Math.abs(x[0] + x[2] - y[0] - y[2]) < 48 && Math.abs(x[1] + x[3] - y[1] - y[3]) < 48; if (!there) return false; }
        return true;
    }

    /** Nothing on the page is known, so it went too far. */
    private void astray(PickPage p) {
        if (moved == 0 || backs++ > 3) { over(p, "nothing here is known"); return; }
        final int half = -moved / 2;
        h.move(p.list, half);
        still(450, 2000, q -> { moved += half; if (moved == 0) moved = -half; next(q); });
    }

    private void tap(PickPage p, PickPage.Item it, int tries) {
        final int[] before = numbers(p), at = tries == 0 ? new int[] {it.x, it.y} : p.another(it, tries - 1);
        final int windows = p.windows();
        final boolean was = on(p, it);
        final long[] since = {0, 0, 0};                      // the state was over, the number changed, the little bar closed
        h.tap(at[0], at[1]);
        Consumer<PickPage> judged = q -> judge(it, q, at, before, was, tries);
        when(100, blind ? 450 : SLOW, q -> {
            long now = h.now();
            if (!selecting(q)) { if (since[0] == 0) since[0] = now; return now - since[0] > 450; }
            since[0] = 0;
            if (blind) return false;
            PickPage.Item u = rects != null ? null : q.under(at[0], at[1]);
            boolean marks = !sign.isEmpty() && u != null && on(q, u) != was;
            if (by(before, numbers(q)) != 0) {
                if (since[1] == 0) since[1] = now;
                return sign.isEmpty() || marks || now - since[1] > 700;            // its mark may come a moment after the number
            }
            if (marks && u.same(it) && !counted(before, numbers(q))) return true;
            // The tap only closed the little bar with emojis.
            if (q.windows() < windows) { if (since[2] == 0) since[2] = now; return now - since[2] > 650; }
            return false;
        }, judged, judged);
    }

    /** What a tap has done, by what the app says now. */
    private void judge(PickPage.Item it, PickPage q, int[] at, int[] before, boolean was, int tries) {
        if (gone(q) || !selecting(q)) { lost(q); return; }
        if (blind) { one(it, 1); next(q); return; }
        final int[] now = numbers(q);
        final boolean counted = counted(before, now);
        final PickPage.Item under = rects != null ? it : q.under(at[0], at[1]);
        final boolean stays = under != null && under.same(it);
        final int by = counted ? by(before, now) : !stays || on(q, under) == was ? 0 : was ? -1 : 1;
        if (by > 0) {
            if (!stays || !sign.isEmpty() && !on(q, under) && !under.head && !under.tail) { over(q, "another one may have been hit"); return; }
            if (counted && numbers.size() > 1) { List<PickPage.Count> real = new ArrayList<>(); for (int i = 0; i < now.length; i++) if (before[i] >= 0 && now[i] - before[i] == by) real.add(numbers.get(i)); numbers = real; total = number(q) - by; }
            if (total + by > want) { h.tap(at[0], at[1]); when(100, SLOW, r -> number(r) == total, r -> shorter(r, "The next one counts as " + by), r -> over(r, "too many")); return; }
            if (tries > 0) {                                 // the tap before this one may still be on its way, and would undo it
                late = true;
                later(1000, () -> { PickPage r = look(); if (counted ? by(before, numbers(r)) != by : !on(r, r.under(at[0], at[1]))) over(r, "a tap came late"); else { one(it, by); next(r); } });
                return;
            }
            one(it, by);
            next(q);
            return;
        }
        if (by < 0) {
            // That one was selected already. Once more puts it back, and tells where the page really is.
            h.log("one was selected already");
            if (under == null || probes++ > 24) { over(q, "one was unselected"); return; }
            h.tap(at[0], at[1]);
            when(100, SLOW, r -> counted ? by(before, numbers(r)) == 0 : on(r, r.under(at[0], at[1])), r -> {
                PickPage.Item u = rects != null ? null : r.under(at[0], at[1]);
                if (u == null || !u.same(under)) { over(r, "the page moved while one was put back"); return; }
                limit = Math.min(limit, last - order(r).indexOf(u));
                if (earlier != null) { chain.clear(); chain.addAll(copy(earlier)); moved = movedBefore; }
                upto = last + 1;                             // what was passed over since then was looked at in the wrong place
                next(r);
            }, r -> over(r, "it couldn't be put back"));
            return;
        }
        // Nothing happened. It's tapped again where it is now.
        h.log("a tap did nothing, try " + (tries + 1));
        if (tries >= 3) { if (picked == 0) over(q, "taps do nothing"); else shorter(q, "The next one can't be selected"); return; }
        PickPage.Item again = rects != null ? it : find(q, it, 12);
        if (again == null || again.x < 0) { next(q); return; }
        tap(q, again, tries + 1);
    }

    /** One more is selected: the next in the chain that's wanted. */
    private void one(PickPage.Item it, int by) {
        while (upto < chain.size() && chain.get(upto).skip) upto++;
        last = upto++;
        picked++;
        total += by;
        earlier = null;                                      // it wasn't selected yet, so the page is where it was thought to be
    }

    /** The selecting itself is over: a tap opened something, or ended it. */
    private void lost(PickPage q) {
        h.log((gone(q) ? "another page: " : "not selecting any more: ") + q.describe());
        if (!gone(q)) { over(q, "the app stopped selecting"); return; }
        // Back from there, and on with what's still selected.
        if (!q.c.front.equals(app) || aways++ > 2) { finish(false, "That opened something else, so I stopped"); return; }
        h.back();
        when(350, 2500, r -> !gone(r), r -> still(250, 1500, s -> { if (selecting(s)) next(s); else over(s, "nothing is selected any more"); }), r -> fail("That opened something else, so I stopped"));
    }

    /** Things don't add up. Everything is unselected, and it begins again with what's there now. */
    private void over(PickPage p, String because) {
        h.log("begins again: " + because);
        if (++overs > 4) { unselect(p, 0, () -> { none(); fail("The page kept changing, so nothing is selected. Say it again"); }); return; }
        backs = probes = ends = 0;
        final PickPage.Item begin = chain.isEmpty() ? null : chain.get(0).copy();
        final boolean way = travelled;
        unselect(p, 0, () -> still(400, 1800, q -> {
            nothing();
            if (gone(q)) { fail("That page is gone, so nothing is selected"); return; }
            if (end.equals("latest") || whole) newestEnd(q, 0); else if (way) back(q, begin, 0); else first(q, 0);
        }));
    }

    /** To the one it began with, which was somewhere on the page when it was asked for. Only when that one can be told from others. */
    private void back(PickPage p, PickPage.Item begin, int tries) {
        if (begin != null && !begin.key.isEmpty()) for (PickPage.Item i : p.items()) if (!i.head && !i.tail && i.same(begin)) { start = i; first(p, 0); return; }
        if (begin == null || begin.key.isEmpty() || tries > 12 || !goesOn(p, !down)) { fail("The page kept changing, so nothing is selected. Say it again"); return; }
        h.move(p.list, (down ? 6 : -6) * p.list.height() / 10);
        still(380, 1800, q -> back(q, begin, tries + 1));
    }

    private void shorter(PickPage p, String because) { why = because; few = true; want = total; enough(p); }

    /** All that's wanted is selected, as far as the taps tell. The app has the last word. */
    private void enough(PickPage p) {
        later(late ? 900 : 180, () -> {
            PickPage q = look();
            if (gone(q) || !selecting(q)) { if (total == 0 && !gone(q)) { fail("Nothing could be selected"); return; } lost(q); return; }
            List<PickPage.Item> l = order(q);
            int now = number(q), k = place(q, l);
            PickPage.Item off = k == Integer.MIN_VALUE ? null : wrong(q, l, k);
            if (off != null) { mend(q, off); return; }
            if (now >= 0 && now != total) { over(q, "the app says " + now + " and it should be " + total); return; }
            if (every) { everything(q); return; }
            if (verb.isEmpty()) finish(true, selected(q)); else act(q);
        });
    }

    /** One is held, and now the app's own button takes the rest. */
    private void everything(PickPage p) {
        every = false;
        final int[] before = numbers(p);
        Scene.Thing k = p.key("all");
        if (k == null) { unselect(p, 0, () -> { none(); fail("This app has no “select all” here. Say how many, up to " + PickSay.MOST); }); return; }
        h.press(k);
        when(300, 3500, q -> by(before, numbers(q)) > 0 || !sign.isEmpty() && onAll(q), q -> {
            int n = number(q);
            total = n > 0 ? n : 0;
            picked = upto = 0;                               // which ones isn't known one by one
            last = -1;
            finish(true, (n > 0 ? "All " + PickSay.count(n, what) : "All of them are") + " selected" + can(q));
        }, q -> finish(true, "I pressed “select all”, but the app doesn't say how many are selected"));
    }

    private boolean onAll(PickPage q) { for (PickPage.Item i : q.items()) if (!on(q, i)) return false; return q.items().size() > 1; }

    /** "5 messages selected. Say “forward them to” and a name…" */
    private String selected(PickPage p) {
        String s = !few ? PickSay.count(total, what) + " selected" : why.isEmpty() ? "There " + (total == 1 ? "is" : "are") + " only " + PickSay.count(total, what) + ", and " + (total == 1 ? "it's" : "they're") + " selected" : why + ", so " + (total == 1 ? "1 is" : total + " are") + " selected";
        if (blind) s += ", if the app took every tap";
        if (guessed) s += ", counted from the " + (down ? "top" : "bottom");
        return s + can(p);
    }

    /** What can be said now. */
    private String can(PickPage p) {
        List<String> l = new ArrayList<>();
        String it = total == 1 ? "it" : "them";
        if (p.key("forward") != null) l.add("“forward " + it + " to” and a name"); else if (p.key("share") != null) l.add("“share " + it + " with” and a name");
        if (p.key("delete") != null) l.add("“delete " + it + "”");
        l.add("“two more”");
        return ". Say " + String.join(", ", l.subList(0, l.size() - 1)) + (l.size() > 1 ? " or " : "") + l.get(l.size() - 1);
    }

    // ------------------------------------------------------------------ more, fewer, none

    /** What was selected here is still what's selected: the same page, the same number, and the same ones in sight. */
    private boolean known(PickPage p) {
        if (!p.c.front.equals(app) || chain.isEmpty() || last < 0 || p.chat != chat) return false;
        int n = number(p);
        if (n >= 0 && n != total) return false;
        moved = 0;
        limit = Integer.MAX_VALUE;
        List<PickPage.Item> l = order(p);
        return place(p, l) != Integer.MIN_VALUE;
    }

    /** "Two more", "and the next one", "unselect the last one". */
    private void further(OneShot o, PickPage p) {
        if (!selecting(p)) { fail("Nothing is selected yet. Say “select 5 messages” or “select the latest photo”"); return; }
        PickPage q = look();
        if (!known(q) && !adopt()) { fail("I can't tell which ones are selected. Say “unselect”, and then how many you want"); return; }
        q = look();
        if (o.app.equals("less")) { fewer(q, Math.min(o.n, picked)); return; }
        want = total + o.n;
        if (want > PickSay.MOST) { fail("I can select up to " + PickSay.MOST + " at once"); return; }
        start = chain.get(0);
        guessed = false;
        windows = q.windows();
        next(q);
    }

    /** Somebody else selected them, so the page has to tell which ones. */
    private boolean adopt() {
        forget();
        what = "items";
        PickPage q = look();
        chat = q.chat;
        app = q.c.front;
        what = chat ? "messages" : !q.items().isEmpty() && q.grid ? "photos" : "items";
        q = look();
        from = "";
        down = !chat && q.newest() != PickPage.BOTTOM;
        List<PickPage.Item> l = order(q);
        int first = -1, last = -1, n = 0;
        for (int i = 0; i < l.size(); i++) if (!q.marks(l.get(i)).isEmpty()) { sign.addAll(q.marks(l.get(i))); if (first < 0) first = i; last = i; n++; }
        boolean says = false;
        for (PickPage.Count k : q.counts()) if (k.sure || q.bar()) { says = true; if (k.n == n) numbers.add(k); }
        if (n == 0 || last - first + 1 != n || says && numbers.isEmpty()) return false;
        chain.addAll(l.subList(first, l.size()));
        picked = total = upto = n;
        last = n - 1;
        return true;
    }

    private void fewer(PickPage p, int n) {
        if (n <= 0) { finish(true, picked == 0 ? "Nothing is selected now" : PickSay.count(total, what) + " still selected"); return; }
        List<PickPage.Item> l = order(p);
        int k = place(p, l), i = last - k;
        if (k == Integer.MIN_VALUE || i < 0 || i >= l.size() || l.get(i).x < 0) { fail("The last one isn't to be seen here. Scroll to it first"); return; }
        learn(l, k);
        final PickPage.Item it = l.get(i);
        final int[] before = numbers(p);
        h.tap(it.x, it.y);
        when(150, SLOW, q -> picked == 1 && !selecting(q) || by(before, numbers(q)) < 0 || !counted(before, numbers(q)) && !on(q, q.under(it.x, it.y)), q -> { total = picked == 1 ? 0 : total + (counted(before, numbers(q)) ? by(before, numbers(q)) : -1); picked--; upto = last--; while (last >= 0 && chain.get(last).skip) last--; later(200, () -> fewer(look(), n - 1)); },
                q -> fail("It's still selected"));
    }

    /** The app's own way out of selecting, or back. */
    private void unselect(PickPage p, int tries, Runnable then) {
        if (!app.isEmpty() && gone(p) || !selecting(p)) { then.run(); return; }
        if (tries > 3) { fail("They're still selected"); return; }
        Scene.Thing x = p.key("close");
        if (x != null && tries < 2) h.press(x); else h.back();
        when(200, 1500, q -> !selecting(q), q -> then.run(), q -> unselect(q, tries + 1, then));
    }

    // ------------------------------------------------------------------ what's done with them

    /** "Forward them to Dad": what's selected on the page right now, whoever selected it. */
    private void them(PickPage p) {
        if (!selecting(p)) { fail("Nothing is selected"); return; }
        PickPage q = look();
        if (!known(q)) app = q.c.front;
        if (!known(q) && !adopt()) {
            numbers = new ArrayList<>();
            sign = new HashSet<>();
            picked = total = upto = 0;
            last = -1;
            for (PickPage.Count k : q.counts()) if (total == 0 && k.n > 0 && (k.sure || q.bar())) { numbers.add(k); total = k.n; }
        }
        few = false;
        act(look());
    }

    private String some() { return total > 0 ? PickSay.count(total, what) : "what's selected"; }
    private String they(String is) { return (total == 1 ? "It's" : "They're") + is; }

    private void act(PickPage p) {
        if (few && !why.isEmpty() || few && total == 0) { verb = ""; finish(true, selected(p)); return; }         // not what was asked for, so it's not done with them unasked
        // The app for SMS forwards by SMS, so there it goes through the phone's page for sharing.
        final boolean gives = verb.matches("forward|share"), sms = gives && h.sms(p.c.front);
        final String[] tries = sms ? new String[] {"share"} : verb.equals("forward") || verb.equals("share") && chat ? new String[] {"forward", "share"} : verb.equals("share") ? new String[] {"share", "forward"} : new String[] {verb};
        if (verb.equals("delete")) {
            final String there = p.c.front;
            final int were = number(p);
            h.ask("Delete " + some() + "?", detail(), "Delete", () -> {
                if (!busy) return;
                PickPage now = look();
                // Until the yes, anything can have happened: another page, or something was tapped by hand.
                if (!now.c.front.equals(there) || !selecting(now) || other(now) || number(now) != were) { fail("It isn't the same selection any more, so nothing was deleted"); return; }
                button(now, tries, this::delete);
            }, () -> { if (busy) fail("Not deleted. " + they(" still selected")); });
            return;
        }
        about = detail();
        button(p, tries, k -> {
            if (gives) {
                if (sendsAtOnce(k)) { fail("“Send” would send " + (total == 1 ? "it" : "them") + " right away in this app, to whoever is open there, so I left that to you. " + they(" still selected")); return; }
                hand(k);
                return;
            }
            if (h.held(verb, some())) { finish(true, "Test: “" + verb + "” was held back"); return; }
            h.press(k);
            final String done = (verb.equals("copy") ? "Copied " : verb.equals("star") ? "Starred " : "Saved ") + some();
            still(500, 2000, q -> finish(true, done));
        });
    }

    private static final java.util.regex.Pattern GALLERY = java.util.regex.Pattern.compile("(?i).*(?:gallery|photos?|album|files?|filemanager|documentsui|explorer).*");

    /** In a gallery "Send" is the word for sharing, and asks who. In a chat app it sends, to the chat that's open. */
    private boolean sendsAtOnce(Scene.Thing k) {
        String l = Fuzzy.normalize(!k.text.isEmpty() ? k.text : k.other);
        return l.startsWith("send") && !k.id.toLowerCase(java.util.Locale.ROOT).contains("share") && !GALLERY.matcher(k.app.isEmpty() ? app : k.app).matches();
    }

    /** Finds the app's own button, also behind "more options". */
    private void button(PickPage p, String[] names, Consumer<Scene.Thing> then) {
        for (String n : names) { Scene.Thing k = p.key(n); if (k != null) { then.accept(k); return; } }
        final Scene.Thing more = p.key("more");
        if (more == null) { missing(p); return; }
        final int windows = p.windows(), things = p.c.all.size();
        h.press(more);
        when(250, 2200, q -> { for (String n : names) if (q.key(n) != null) return true; return false; }, q -> { for (String n : names) { Scene.Thing k = q.key(n); if (k != null) { then.accept(k); return; } } },
                q -> { if (q.windows() > windows || q.menu() && q.c.all.size() != things) h.back(); missing(q); });
    }

    private void missing(PickPage p) {
        h.log("no button for " + verb + ": " + p.describe());
        if (verb.matches("forward|share") && h.sms(p.c.front)) { fail("This app would send " + (total == 1 ? "it" : "them") + " as an SMS, so I left that to you. " + they(" still selected")); return; }
        fail("This app has no “" + verb + "” for " + (total == 1 ? "it" : "these") + ". " + they(" still selected"));
    }

    private String detail() {
        StringBuilder b = new StringBuilder(from.isEmpty() ? "" : "From " + from);
        String a = chat && last >= 0 && last < chain.size() ? chain.get(0).brief : "", z = chat && last > 0 && last < chain.size() ? chain.get(last).brief : "";
        String words = a.isEmpty() && z.isEmpty() ? "" : picked == 1 ? "“" + Spot.cut(a, 120) + "”" : z.isEmpty() || a.isEmpty() ? "" : "“" + Spot.cut(z, 60) + "” to “" + Spot.cut(a, 60) + "”";      // the older one first, as in the chat
        if (!words.isEmpty()) b.append(b.length() > 0 ? ": " : "").append(words);
        return b.toString();
    }

    private void delete(Scene.Thing k) {
        if (h.held("delete", some())) { finish(true, "Test: deleting was held back"); return; }
        final List<String> had = look().answers();
        h.press(k);
        when(350, 3000, q -> !news(q, had).isEmpty() || !selecting(q), q -> {
            List<String> l = news(q, had), say = new ArrayList<>();
            if (l.isEmpty()) { String s = some(); none(); finish(true, "Deleted " + s); return; }
            for (String s : l) say.add("“tap " + s.toLowerCase(java.util.Locale.ROOT) + "”");
            finish(true, "The app asks. Say " + String.join(" or ", say));
        }, q -> finish(true, "Look at the screen. The app wants to know something first"));
    }

    private static List<String> news(PickPage q, List<String> had) { List<String> l = new ArrayList<>(q.answers()); l.removeAll(had); return l; }

    // ------------------------------------------------------------------ who gets them

    /** The app's list of people comes up, or the phone's page for sharing. */
    private void hand(Scene.Thing key) {
        final boolean wasChat = chat;
        h.press(key);
        chat = false;
        when(350, 7000, q -> q.people() || !q.chat && q.app("whatsapp") != null, this::people, q -> { chat = wasChat; fail("The list of people didn't come up"); });
    }

    private void people(PickPage q) {
        if (names.isEmpty()) { whoUntil = h.now() + 25_000; finish(true, "Who should get " + (total == 1 ? "it" : "them") + "?"); return; }
        if (q.people()) { choose(q, 0); return; }
        h.press(q.app("whatsapp"));
        when(500, 8000, PickPage::people, r -> choose(r, 0), r -> fail("WhatsApp didn't show who to send to. Nothing was sent"));
    }

    /** "Dad", after "Who should get them?" */
    void who(List<String> who) {
        run++;
        busy = true;
        begun = h.now();
        whoUntil = 0;
        backs = 0;
        names = new ArrayList<>(who);
        chosen.clear();
        PickPage p = look();
        if (!p.people() && p.app("whatsapp") == null) { fail("The list of people isn't open any more"); return; }
        people(p);
    }

    private void choose(PickPage p, int i) {
        if (i >= names.size()) { send(); return; }
        final String name = names.get(i);
        Scene.Thing box = p.box(), key = box == null ? p.key("search") : null;
        if (key != null && backs++ < 4) { h.press(key); when(300, 3500, q -> q.box() != null, q -> choose(q, i), q -> row(name, i)); return; }
        if (box == null) { row(name, i); return; }
        h.write(box, name.replaceFirst("(?i) group$", ""));
        later(900, () -> row(name, i));
    }

    private void row(String name, int i) {
        final String look = name.replaceFirst("(?i) group$", "");
        when(0, 5000, q -> q.person(look, h::fits) != null, q -> {
            Scene.Thing row = q.person(look, h::fits);
            final String exact = row.text.replaceAll("[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]+", "").trim();
            h.press(row);
            chosen.add(exact);
            when(350, 4000, r -> r.key("send") != null, r -> choose(r, i + 1), r -> { leave(4); fail("Couldn't choose " + exact + ". Nothing was sent"); });
        }, q -> { leave(4); fail("There's nobody called “" + name + "” to send " + (total == 1 ? "it" : "them") + " to. Nothing was sent"); });
    }

    private void send() {
        final String to = chosen.size() < 2 ? String.join("", chosen) : String.join(", ", chosen.subList(0, chosen.size() - 1)) + " and " + chosen.get(chosen.size() - 1);
        final boolean forward = verb.equals("forward") || what.equals("messages");
        final String there = look().c.front;
        h.ask((forward ? "Forward " : "Send ") + some() + " to " + to + "?", about, forward ? "Forward" : "Send", () -> {
            if (!busy) return;
            // Until the yes, another page can have come up, with a "Send" of its own.
            PickPage now = look();
            if (!now.c.front.equals(there) || !now.people()) { fail("Another page has come up, so nothing was sent"); return; }
            if (h.held("send", (forward ? "forwarding " : "sending ") + some() + " to " + to)) { leave(4); later(1500, () -> finish(true, "Test: sending to " + to + " was held back")); return; }
            Scene.Thing k = look().key("send");
            if (k == null) { fail("Couldn't find the send button. Nothing was sent"); return; }
            h.press(k);
            sent((forward ? "Forwarded " : "Sent ") + some() + " to " + to, false, there);
        }, () -> { if (!busy) return; leave(4); fail("Not sent"); });
    }

    /** Photos get one more page before they go. That belongs to the same yes. */
    private void sent(String done, boolean twice, String there) {
        when(900, 7000, q -> !q.c.front.equals(there) || q.key("send") == null || q.chat || !twice && !q.people(), q -> {
            Scene.Thing k = q.c.front.equals(there) ? q.key("send") : null;
            if (k != null && !q.chat) { h.press(k); sent(done, true, there); return; }
            none();
            finish(true, done);
        }, q -> fail("It may not have gone. Look at the screen"));
    }

    /** Out of the list of people again, without sending. */
    private void leave(int tries) {
        PickPage p = look();
        if (tries <= 0 || p.chat || !p.people() && p.key("send") == null && p.app("whatsapp") == null) return;
        h.back();
        h.later(450, () -> leave(tries - 1));
    }

    // ------------------------------------------------------------------ only reading them

    /** The newest so many messages of the chat that's open, the oldest first, without selecting anything. Ultra mode works with their words. */
    void read(int n, Consumer<List<PickPage.Item>> got, Consumer<String> no) {
        fresh();
        forget();
        otherwise = no;
        what = "messages";
        want = Math.min(n, PickSay.MOST);
        end = "latest";
        PickPage p = look();
        String off = h.offLimits(p.c.front);
        if (off != null) { fail(off); return; }
        if (!p.chat || p.items().isEmpty()) { fail("I can't see any message in this chat"); return; }
        chat = true;
        app = p.c.front;
        down = false;
        readOn(p, got, 0);
    }

    private void readOn(PickPage p, Consumer<List<PickPage.Item>> got, int tries) {
        List<PickPage.Item> l = order(p);
        if (chain.isEmpty()) {
            Scene.Thing key = p.key("end");
            if (key != null && tries < 10) { h.press(key); still(600, 2500, q -> readOn(q, got, tries + 1)); return; }
            chain.addAll(l);
        } else {
            int k = place(p, l);
            if (k != Integer.MIN_VALUE) learn(l, k); else if (tries > 30) { fail("I lost my place in this chat"); return; }
            moved = 0;
        }
        boolean whole = chain.size() > want || chain.size() == want && !chain.get(want - 1).head;
        if (whole || !goesOn(p, false) || tries > 30) {
            List<PickPage.Item> out = new ArrayList<>(chain.subList(0, Math.min(want, chain.size())));
            Collections.reverse(out);
            otherwise = null;
            busy = false;
            run++;
            got.accept(out);
            return;
        }
        final long was = p.print();
        final int dots = p.list.height() * 45 / 100;
        h.move(p.list, dots);
        still(450, 2000, q -> { if (q.print() == was) { readOn(q, got, 99); return; } moved = dots; readOn(q, got, tries + 1); });
    }
}
