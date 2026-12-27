package com.talkpoint;

import android.app.KeyguardManager;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * "Look at the screen": one picture of the app in front, the words in it (Eyes), the photos in it (PictureFinder), and Android's own list
 * of what's there. All of it becomes one map (ScreenMap). It's said in a sentence, and everything that can be tapped gets a number.
 *
 * It only looks when the person says so, or when another part needs it for what they just asked. The picture stays in memory and is gone
 * at once. What was found is kept for a minute, or until the screen changes, so that "tap play now" needs no second look.
 * Apps for money and passwords, pages with a box for a password, and a locked phone aren't looked at at all.
 *
 * [feature: look at the screen] TalkService only calls it at the places marked "look at the screen".
 */
final class ScreenLook {

    /** What it needs from the service and can't reach itself. */
    interface Hands {
        String front();
        String appName(String pkg);
        /** One picture. small gets the little copy of it, then the words in it. */
        void see(Eyes.Small small, Eyes.Then then);
        /** Everything Android lists that can be tapped, without what the last look added. */
        List<TalkService.Target> tappable();
        void numbers(List<TalkService.Target> t);
        void choose(List<TalkService.Target> t);
        /** The numbers that are on the screen right now. */
        List<TalkService.Target> shown();
        void act(TalkService.Target t, TalkService.Action a);
        void command(String said);
        /** Working on it, until done() gets the same number back. */
        int begin(String say);
        boolean still(int begun);
        void done(int begun);
        void say(String s);
        void aloud(String s);
        int room();                     // how many letters fit where Talkpoint's words are
    }

    private static final String PASSWORD = "There's a box for a password here, so I don't look", TOO_MUCH = "There's too much on this page for me to look through";
    private static final long LIST_MS = 3000;                // so long it may take to ask for everything on the page: Talkpoint does nothing else meanwhile
    private long listEnds;
    private static final String MONEY = "I never look at apps for money, passwords and permissions";
    private static final long KEEP = 60_000, LATEST = 12_000;

    private final TalkService s;
    private final Hands h;
    private ScreenMap map;                                   // what was found last, or null
    private long at;
    private String app = "";
    private Map<Integer, List<Rect>> over = new HashMap<>();              // the windows that were looked at, and what lies over each of them
    private final Runnable old = this::forget;
    private int turns;                                       // goes up with every look, so that an earlier one that's still at it says nothing any more

    ScreenLook(TalkService s, Hands h) { this.s = s; this.h = h; }

    // ------------------------------------------------------------------ may it?

    /** Why the screen isn't looked at now, or null. */
    private String no() {
        if (s.getSystemService(KeyguardManager.class).isDeviceLocked()) return "Unlock the phone first";
        if (Guard.app(h.front()) != null) return MONEY;
        return null;
    }

    private boolean eyes() { return Eyes.possible() && Features.on(s, Features.EYES); }

    // ------------------------------------------------------------------ asked for

    void start(OneShot o) {
        String no = no();
        if (no != null) { h.say(no); return; }
        final int mine = h.begin("Looking…"), turn = ++turns;
        open.add(turn);
        guarded(mine, turn, () -> look(o, mine, turn));
    }

    private void look(OneShot o, int mine, int turn) {
        Eyes.prepare(s);
        final long t0 = SystemClock.uptimeMillis();
        final ScreenMap.Page page = new ScreenMap.Page();
        final Map<Integer, List<Rect>> windows = new HashMap<>();
        String not = list(page, windows);
        if (not != null) { done(mine, turn); h.say(not); return; }
        final long listMs = SystemClock.uptimeMillis() - t0;
        if (!eyes()) { told(o, ScreenMap.of(page, Collections.emptyList(), Collections.emptyList()), windows, mine, turn, null, listMs, 0); return; }
        final boolean[] ended = {false};
        final List<int[]> pics = Collections.synchronizedList(new ArrayList<>());
        final long[] finder = {0};
        Consumer<Object[]> end = x -> guarded(mine, turn, () -> {
            if (ended[0]) return;
            ended[0] = true;
            if (!h.still(mine)) { open.remove(turn); return; }
            if (turn != turns) { done(mine, turn); return; }
            String since = no();
            if (since != null || !page.pkg.equals(h.front())) { done(mine, turn); h.say(since != null ? since : "The page changed while I was looking. Say it again"); return; }
            @SuppressWarnings("unchecked") List<SeenText.Line> lines = x[0] == null ? new ArrayList<>() : (List<SeenText.Line>) x[0];
            told(o, ScreenMap.of(page, lines, new ArrayList<>(pics)), windows, mine, turn, (String) x[1], listMs, finder[0]);
        });
        h.see((dots, w, high, dot, where) -> { finder[0] = find(dots, w, high, dot, where, pics); }, (lines, problem) -> s.main.post(() -> end.accept(new Object[] {lines, problem})));
        s.main.postDelayed(() -> end.accept(new Object[] {null, "The text reader took too long"}), LATEST);
    }

    private final java.util.Set<Integer> open = new java.util.HashSet<>();         // the looks that are under way

    private void done(int mine, int turn) { if (open.remove(turn)) h.done(mine); }

    /** Nothing that goes wrong here may end Talkpoint, and nothing may stay "looking" for ever. */
    private void guarded(int mine, int turn, Runnable r) {
        try { r.run(); } catch (RuntimeException e) { Log.w(TalkService.TAG, "look at the screen: ", e); done(mine, turn); h.say("Looking at the screen didn't work. Say it again"); }
    }

    /** Looks for pictures in the small copy, on the text reader's own thread. Returns how long that took. */
    private static long find(int[] dots, int w, int high, float dot, Rect where, List<int[]> to) {
        long t = SystemClock.uptimeMillis();
        double x = (double) where.width() / w, y = (double) where.height() / high;
        for (PictureFinder.Found f : PictureFinder.find(dots, w, high, dot))
            to.add(new int[] {where.left + (int) Math.round(f.l * x), where.top + (int) Math.round(f.t * y), where.left + (int) Math.round(f.r * x), where.top + (int) Math.round(f.b * y), f.kind.ordinal()});
        return SystemClock.uptimeMillis() - t;
    }

    private void told(OneShot o, ScreenMap m, Map<Integer, List<Rect>> windows, int mine, int turn, String problem, long listMs, long finderMs) {
        map = m;
        over = windows;
        at = SystemClock.uptimeMillis();
        app = m.page.pkg;
        s.main.removeCallbacks(old);
        s.main.postDelayed(old, KEEP + 500);
        done(mine, turn);
        List<ScreenMap.Thing> all = m.tappable();
        String words = ScreenTold.say(m, h.room());
        Log.i(TalkService.TAG, "look at the screen: " + ScreenTold.kind(m) + ", " + all.size() + " numbers; " + m.listed + " listed, " + m.read + " read, " + m.found + " seen, " + m.pictures.size() + " pictures; list " + listMs + " ms, pictures " + finderMs + " ms"
                + (eyes() ? ", picture " + Eyes.pictureMs + " ms, all " + Eyes.lastMs + " ms" : ", without a picture") + (problem == null ? "" : "; " + problem));
        if (Private.open()) Log.i(TalkService.TAG, "look at the screen says: " + words + " | " + m.things);
        if (o.app.equals("find")) { point(o.text, m); return; }
        // "… and tap play": that's what was wanted, and what's there needn't be told.
        if (!o.text.isEmpty() && o.app.isEmpty()) { h.command(o.text); return; }
        if (problem != null && all.size() < 3) { h.say(problem); if (!all.isEmpty()) h.numbers(targets(all)); return; }
        final Mind mind = Minds.seeing(s);
        h.say(words);
        if (!all.isEmpty()) h.numbers(targets(all));
        if (mind == null) { if (o.app.equals("ask")) h.say("Answering that takes a stronger AI. Set one up for ultra mode in Controls. " + words); h.aloud(words); return; }
        ask(mind, o, m, words);
    }

    /** The stronger AI that was set up for ultra mode says it in its own words. Until then, and when it can't, the rules have said it already. */
    private void ask(Mind mind, OneShot o, ScreenMap m, String words) {
        final String question = ScreenTold.list(m, 3000) + (o.app.equals("ask") ? "\n\nTheir question: " + o.text : "");
        final long t = SystemClock.uptimeMillis();
        final boolean[] spoken = {false};
        Runnable rules = () -> { if (!spoken[0] && map == m) { spoken[0] = true; h.aloud(words); } };
        s.main.postDelayed(rules, 6000);                     // nobody waits longer than that to hear something
        new Thread(() -> {
            String got = null, why = null;
            try { got = mind.ask(ScreenTold.SYSTEM, ScreenTold.EXAMPLES, question, 90).replaceAll("\\s+", " ").trim(); } catch (Exception e) { why = e.getMessage(); }
            final String said = got == null || got.isEmpty() || got.length() > 600 ? null : got, wrong = why;
            s.main.post(() -> {
                Log.i(TalkService.TAG, "look at the screen, in the AI's words after " + (SystemClock.uptimeMillis() - t) + " ms: " + (said == null ? "nothing, " + wrong : Private.of(said)));
                s.main.removeCallbacks(rules);
                if (map != m) return;                        // something else has been asked for since, or the page has gone
                if (said == null || SystemClock.uptimeMillis() - t > 15_000) { rules.run(); return; }
                h.say(said);
                if (!spoken[0]) { spoken[0] = true; h.aloud(said); }
            });
        }, "talkpoint-look").start();
    }

    /** "Look at the screen for the total": shows where it is. */
    private void point(String what, ScreenMap m) {
        List<ScreenMap.Thing> f = m.where(what);
        if (f.isEmpty()) { h.say("I don't see “" + what + "” here"); return; }
        String name = f.get(0).name.isEmpty() ? what : f.get(0).name, beside = m.beside(f.get(0));
        if (!beside.isEmpty()) name += ": " + beside;
        h.choose(targets(f));
        h.say(f.size() == 1 ? "There it is: “" + (name.length() > 80 ? name.substring(0, 80) + "…" : name) + "”. Say “one” to tap it" : f.size() + " places. Say a number");
    }

    private static List<TalkService.Target> targets(List<ScreenMap.Thing> of) {
        List<TalkService.Target> out = new ArrayList<>();
        for (ScreenMap.Thing t : of) out.add(target(t));
        return out;
    }

    private static TalkService.Target target(ScreenMap.Thing t) {
        return new TalkService.Target((AccessibilityNodeInfo) t.node, new Rect(t.l, t.t, t.r, t.b), t.name.isEmpty() && t.what == ScreenMap.What.PICTURE ? "the picture" : t.name);
    }

    // ------------------------------------------------------------------ Android's own list

    /** Android's list of the windows in front, without the bars, the keyboard and what lies behind something else. seen: which windows, and what's over each. Returns why the screen can't be looked at, or null. */
    private String list(ScreenMap.Page p, Map<Integer, List<Rect>> seen) {
        Rect scr = s.screen();
        p.w = scr.width(); p.h = p.low = scr.height();
        p.dp = s.getResources().getDisplayMetrics().density;
        p.pkg = h.front();
        p.app = h.appName(p.pkg);
        p.home = p.pkg.matches(".*(?:launcher|trebuchet|quickstep|\\.home).*");
        List<Rect> above = new ArrayList<>();
        int[] budget = {4000};
        listEnds = SystemClock.uptimeMillis() + LIST_MS;
        boolean first = true;
        try {
            Rect box = null;                                 // a question over the page: only that counts, as nothing else can be tapped
            for (AccessibilityWindowInfo w : s.getWindows()) {
                int type = w.getType();
                if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
                Rect b = new Rect();
                w.getBoundsInScreen(b);
                if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) { above.add(b); if (b.top > scr.height() / 4) p.low = Math.min(p.low, b.top); continue; }
                if (!matters(w, b, scr)) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                if (Guard.app(words(r.getPackageName())) != null) return MONEY;           // next to another app, for example
                if (first) {
                    first = false;
                    if (w.isActive() && b.width() * (long) b.height() < 0.7 * scr.width() * scr.height()) box = b;
                    if (w.getTitle() != null) p.title = w.getTitle().toString();
                } else if (box != null && b.contains(box)) { p.box = true; seen.put(w.getId(), Collections.singletonList(scr)); continue; }
                seen.put(w.getId(), new ArrayList<>(above));
                if (!walk(p, r, scr, 0, above, budget)) return PASSWORD;
                if (budget[0] <= 0) return TOO_MUCH;                                       // a box for a password may be among the rest
                above.add(b);
            }
        } catch (RuntimeException e) { Log.i(TalkService.TAG, "look at the screen: " + e); }
        AccessibilityNodeInfo r = first ? s.getRootInActiveWindow() : null;
        return r != null && !walk(p, r, scr, 0, above, budget) ? PASSWORD : budget[0] <= 0 ? TOO_MUCH : null;
    }

    /** Not the bars at the top and at the bottom. */
    private static boolean matters(AccessibilityWindowInfo w, Rect b, Rect scr) { return w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION || w.getType() == AccessibilityWindowInfo.TYPE_SYSTEM && b.height() >= 0.3 * scr.height(); }

    private boolean walk(ScreenMap.Page p, AccessibilityNodeInfo n, Rect scr, int deep, List<Rect> above, int[] budget) {
        if (n == null || deep > 60 || budget[0]-- <= 0 || !n.isVisibleToUser()) return true;
        if ((budget[0] & 15) == 0 && SystemClock.uptimeMillis() > listEnds) { budget[0] = 0; return true; }
        if (n.isPassword()) return false;
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        boolean in = b.intersect(scr);
        for (Rect a : above) if (in && a.contains(b.centerX(), b.centerY())) in = false;
        if (in) {
            ScreenMap.Listed x = new ScreenMap.Listed();
            x.kind = words(n.getClassName());
            x.kind = x.kind.substring(x.kind.lastIndexOf('.') + 1);
            x.text = words(n.getText());
            x.says = words(n.getContentDescription());
            x.hint = words(n.getHintText());
            if (x.says.isEmpty() && Build.VERSION.SDK_INT >= 28) x.says = words(n.getTooltipText());
            x.id = words(n.getViewIdResourceName());
            x.l = b.left; x.t = b.top; x.r = b.right; x.b = b.bottom;
            x.deep = deep;
            x.types = n.isEditable();
            x.ticks = n.isCheckable();
            x.on = n.isChecked();
            x.slides = n.getRangeInfo() != null && x.kind.contains("SeekBar");
            x.taps = n.isClickable() || n.isLongClickable();
            x.scrolls = n.isScrollable();
            x.node = n;
            if (n.isEditable() && n.isShowingHintText()) x.text = "";
            p.listed.add(x);
        }
        for (int i = 0, all = n.getChildCount(); i < all && budget[0] > 0; i++) if (!walk(p, n.getChild(i), scr, deep + 1, above, budget)) return false;
        return true;
    }

    private static String words(CharSequence s) { return s == null ? "" : s.length() > 1000 ? s.subSequence(0, 1000).toString() : s.toString(); }

    // ------------------------------------------------------------------ what was found stays known for a moment

    /** Still the page that was looked at. now: what Android lists that can be tapped, if that's known already. */
    private boolean fresh(List<TalkService.Target> now) {
        if (map == null) return false;
        Rect scr = s.screen();
        if (SystemClock.uptimeMillis() - at > KEEP || scr.width() != map.page.w || scr.height() != map.page.h || !app.equals(h.front()) || no() != null) { map = null; return false; }
        List<int[]> all = new ArrayList<>();
        for (TalkService.Target t : now == null ? h.tappable() : now) if (t.node != null && !hidden(t)) all.add(new int[] {t.bounds.left, t.bounds.top, t.bounds.right, t.bounds.bottom});
        if (!another() && map.still(all)) return true;
        Log.i(TalkService.TAG, "look at the screen: the page has changed since");
        map = null;
        return false;
    }

    /** A window that wasn't there: a question, a menu, another app next to this one. */
    private boolean another() {
        Rect scr = s.screen(), b = new Rect();
        for (AccessibilityWindowInfo w : s.getWindows()) {
            w.getBoundsInScreen(b);
            if (matters(w, b, scr) && !over.isEmpty() && !over.containsKey(w.getId())) return true;
        }
        return false;
    }

    /** The keyboard, the bars and what lies behind something else aren't on the map. */
    private boolean hidden(TalkService.Target t) {
        if (t.bounds.top >= map.page.low) return true;
        List<Rect> above = over.get(t.node.getWindowId());
        if (above == null) return !over.isEmpty();
        for (Rect a : above) if (a.contains(t.bounds.centerX(), t.bounds.centerY())) return true;
        return false;
    }

    /** "Tap play now", which Android doesn't list, or not under that name. better: how well the best thing in its list fits. False when it isn't known here either. */
    boolean tap(String name, TalkService.Action a, double better) {
        if (map == null || !fresh(null)) return false;
        List<ScreenMap.Thing> f = map.find(name);
        if (f.isEmpty() || better >= 0.72 && !SeenText.plain(f.get(0).name).equals(SeenText.plain(name))) return false;
        Log.i(TalkService.TAG, "look at the screen: known from the last look, " + f.size() + " places");
        if (f.size() > 1) { h.choose(targets(f)); return true; }
        h.act(target(f.get(0)), a);
        return true;
    }

    /** Numbers go on what only the picture showed as well, as long as it's still that page. */
    void add(List<TalkService.Target> to) {
        if (map == null || !map.more() || !fresh(to)) return;
        for (ScreenMap.Thing t : map.tappable()) if (t.seen) to.add(target(t));
    }

    /** Something was tapped. When only the picture showed it, or Android lists next to nothing here, nobody can tell whether the page is still the same. */
    void tapped(TalkService.Target t) { if (map != null && (t.node == null || map.poor())) map = null; }

    void forget() { map = null; }

    // ------------------------------------------------------------------ for other parts

    /**
     * Where the pictures on the screen are, from the top down and from left to right. Empty when there are none, or when the screen may
     * not be looked at. Takes a picture, unless the last look at this very page was a moment ago.
     */
    void pictures(Consumer<List<Rect>> then) {
        if (!Features.on(s, Features.LOOK) || !eyes() || no() != null) { s.main.post(() -> then.accept(new ArrayList<>())); return; }
        if (map != null && SystemClock.uptimeMillis() - at < 10_000 && fresh(null)) { final List<Rect> known = rects(map.pictures); s.main.post(() -> then.accept(known)); return; }
        final ScreenMap.Page page = new ScreenMap.Page();
        if (list(page, new HashMap<>()) != null) { s.main.post(() -> then.accept(new ArrayList<>())); return; }
        final List<int[]> pics = Collections.synchronizedList(new ArrayList<>());
        final long[] ms = {0};
        final boolean[] ended = {false};
        final Runnable end = () -> {
            if (ended[0]) return;
            ended[0] = true;
            List<int[]> only = new ArrayList<>();
            synchronized (pics) { for (int[] x : pics) if (x[4] == PictureFinder.Kind.PICTURE.ordinal() && x[1] < page.low) only.add(x); }
            Log.i(TalkService.TAG, "look at the screen: " + only.size() + " pictures found for another part in " + ms[0] + " ms, picture " + Eyes.pictureMs + " ms");
            then.accept(rects(only));
        };
        h.see(new Eyes.Small() {
            @Override public void seen(int[] dots, int w, int high, float dot, Rect where) { ms[0] = find(dots, w, high, dot, where, pics); }
            @Override public boolean alone() { return true; }
        }, (lines, problem) -> s.main.post(end));
        s.main.postDelayed(end, 4000);
    }

    /** For tests on the phone: "map" writes down what's known, "numbers" which ones are on the screen, "pictures" looks for them the way another part does. */
    void test(String what) {
        if (what.equals("numbers")) { int i = 0; for (TalkService.Target t : h.shown()) Log.i(TalkService.TAG, "LOOK number " + ++i + " '" + t.label + "' at " + t.bounds.centerX() + "," + t.bounds.centerY()); Log.i(TalkService.TAG, "LOOK numbers=" + i); return; }
        if (what.equals("pictures")) { pictures(r -> Log.i(TalkService.TAG, "LOOK pictures=" + r.size() + (r.isEmpty() ? "" : " first=" + r.get(0).toShortString() + " last=" + r.get(r.size() - 1).toShortString()))); return; }
        if (map == null) { Log.i(TalkService.TAG, "LOOK nothing is known"); return; }
        int n = 0;
        for (ScreenMap.Thing t : map.things) Log.i(TalkService.TAG, "LOOK " + (t.taps ? ++n + " " : "- ") + t + " at " + t.x() + "," + t.y() + (t.more.isEmpty() ? "" : " | " + t.more));
        Log.i(TalkService.TAG, "LOOK numbers=" + n + " fresh=" + fresh(null));
    }

    private static List<Rect> rects(List<int[]> of) { List<Rect> out = new ArrayList<>(); for (int[] x : of) out.add(new Rect(x[0], x[1], x[2], x[3])); return out; }
}
