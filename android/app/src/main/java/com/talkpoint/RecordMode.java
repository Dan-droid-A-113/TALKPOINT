package com.talkpoint;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/**
 * Record action: the person does something once, gives it a name, and says "commit" and the name to have it done again.
 *
 * This is the part that touches the phone. What a step is, how it's found again and what is said for it are worked out in
 * Recorder, Scene, Replay and RecordSay. The recordings stay on this phone. Nothing is written down in banking and payment
 * apps, and no passwords.
 *
 * [feature: record action] TalkService calls it at the places marked "record action".
 */
final class RecordMode {

    /** What it needs from the service. */
    interface Host {
        void say(String words);
        void turn();                                       // the next words answer what was asked, so they're big
        boolean launch(String app, boolean fresh);
        String appOf(String label);                        // the installed app that's called this, or null
        String called(String app);
        void through(long ms, Runnable gesture);           // Talkpoint's own windows keep out of the way
        void command(String said);
        boolean idle();
        void raise();                                      // Talkpoint's own buttons above everything again
        void ask(String title, String detail, String yes, Runnable go, Runnable no, String saidNo);
        boolean busyCalling();
        Rect mark();                                       // where the red mark is, empty while words are showing there
        void window(long ms);                              // what's said now counts, without "Talkpoint" in front
        void changed();                                    // recording or not: the mark at the top
        void shows(String label);                          // and what's next to it: "Recording · 3"
        void stopOthers();                                 // number mode, typing mode
        OneShot.World world();
        boolean plain(String said);                        // one of the short commands, like "take screenshot"
        boolean typing(String said);                       // it went into a text box
        void undo(String what, Runnable how);
    }

    private static final String TAG = TalkService.TAG;
    private static final long LONGEST = 15 * 60_000, NAMING = 25_000;
    private static final int EVENTS = AccessibilityEvent.TYPE_VIEW_CLICKED | AccessibilityEvent.TYPE_VIEW_LONG_CLICKED | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
            | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED | AccessibilityEvent.TYPE_WINDOWS_CHANGED;

    private final TalkService s;
    private final Handler main;
    private final Host host;

    RecordMode(TalkService s, Handler main, Host host) { this.s = s; this.main = main; this.host = host; }

    private static long now() { return SystemClock.uptimeMillis(); }

    // ------------------------------------------------------------------ what's kept

    private static SharedPreferences store(Context c) { return c.getSharedPreferences(TestRun.active(c) ? "recordings_test" : "recordings", Context.MODE_PRIVATE); }

    static List<String> names(Context c) {
        List<String> out = new ArrayList<>();
        for (Recording r : all(c)) out.add(r.name);
        return out;
    }

    static List<Recording> all(Context c) {
        List<Recording> out = new ArrayList<>();
        for (Object v : new TreeMap<String, Object>(store(c).getAll()).values()) try { out.add(Recording.read(String.valueOf(v))); } catch (IllegalArgumentException e) { Log.i(TAG, "a recording can't be read: " + e.getMessage()); }
        return out;
    }

    static Recording get(Context c, String name) {
        String v = store(c).getString(Recording.key(name), null);
        try { return v == null ? null : Recording.read(v); } catch (IllegalArgumentException e) { return null; }
    }

    static void put(Context c, Recording r) { store(c).edit().putString(Recording.key(r.name), r.write()).commit(); OneShot.forget(); }
    static void remove(Context c, String name) { store(c).edit().remove(Recording.key(name)).commit(); OneShot.forget(); }
    static void forgetTests(Context c) { c.getSharedPreferences("recordings_test", Context.MODE_PRIVATE).edit().clear().commit(); OneShot.forget(); }

    /** From the file that a computer put there, or null. */
    static Recording fromFile(java.io.File f) throws java.io.IOException {
        if (f.length() > 500_000) throw new IllegalArgumentException("That file is too big to be a recording");
        return Recording.read(new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ what's on the screen

    private Set<String> homes;

    boolean launcher(String app) {
        if (homes == null) {
            homes = new HashSet<>(Arrays.asList("com.android.launcher", "com.android.launcher3", "net.oneplus.launcher", "com.google.android.apps.nexuslauncher", "com.oppo.launcher", "com.miui.home", "com.sec.android.app.launcher"));
            try { for (android.content.pm.ResolveInfo r : s.getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)) homes.add(r.activityInfo.packageName); }
            catch (RuntimeException e) { Log.i(TAG, "home screens: " + e); }
            homes.remove("com.android.settings");                 // it has one for emergencies
        }
        return homes.contains(app);
    }

    private static boolean off(String app) { return Guard.app(app) != null && !Recorder.passing(app); }

    private String front() {
        AccessibilityNodeInfo r = s.getRootInActiveWindow();
        return r == null || r.getPackageName() == null ? "" : r.getPackageName().toString();
    }

    /** Everything that can be seen, the topmost window first, without what's Talkpoint's own. */
    Scene scene() {
        Rect scr = s.screen();
        Scene c = new Scene(scr.width(), scr.height());
        c.front = front();
        int[] budget = {4000};
        sceneEnds = SystemClock.uptimeMillis() + 1500;                    // on a page with thousands of things only the first ones are kept, or every touch would wait for it
        int win = 0;
        for (AccessibilityWindowInfo w : s.getWindows()) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
            if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                Rect b = new Rect();
                w.getBoundsInScreen(b);
                if (!b.isEmpty() && b.top > scr.height() / 5) c.keys = c.keys < 0 ? b.top : Math.min(c.keys, b.top);
                continue;
            }
            AccessibilityNodeInfo r = w.getRoot();
            if (r != null) add(c, r, -1, win++, scr, 0, budget);
        }
        return c;
    }

    private long sceneEnds;

    private void add(Scene c, AccessibilityNodeInfo n, int up, int win, Rect scr, int deep, int[] budget) {
        if (n == null || deep > 60 || budget[0]-- <= 0 || up >= 0 && !n.isVisibleToUser()) return;
        if ((budget[0] & 15) == 0 && SystemClock.uptimeMillis() > sceneEnds) { budget[0] = 0; return; }
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        int me = up;
        if (up < 0 || !b.isEmpty() && b.intersect(scr)) {
            Scene.Thing t = c.add(up, win);
            fill(t, n, b);
            me = t.at;
        }
        for (int i = 0, all = n.getChildCount(); i < all && budget[0] > 0; i++) add(c, n.getChild(i), me, win, scr, deep + 1, budget);
    }

    private void fill(Scene.Thing t, AccessibilityNodeInfo n, Rect b) {
        t.left = b.left; t.top = b.top; t.right = b.right; t.bottom = b.bottom;
        t.app = str(n.getPackageName());
        t.id = Spot.shortId(n.getViewIdResourceName());
        String k = str(n.getClassName());
        t.kind = k.substring(k.lastIndexOf('.') + 1);
        t.tap = n.isClickable();
        t.hold = n.isLongClickable();
        t.check = n.isCheckable();
        t.on = n.isChecked();
        t.scroll = n.isScrollable();
        t.focus = n.isFocused();
        t.secret = n.isPassword();
        t.off = !n.isEnabled();
        t.order = n.getDrawingOrder();
        t.node = n;
        String text = str(n.getText()), other = str(n.getContentDescription()), hint = str(n.getHintText());
        if (n.isEditable()) {
            t.box = true;
            t.text = real(n);
            t.other = !hint.isEmpty() ? hint : !other.isEmpty() ? other : t.text.isEmpty() ? text : "";
        } else {
            t.text = text;
            t.other = !other.isEmpty() ? other : !hint.isEmpty() ? hint : Build.VERSION.SDK_INT >= 28 ? str(n.getTooltipText()) : "";
        }
    }

    private static String str(CharSequence c) { return c == null ? "" : c.length() > 20_000 ? c.subSequence(0, 20_000).toString() : c.toString(); }

    /** Without the marks at both ends that nobody sees. WhatsApp puts one in front of what's typed into its search. */
    private static String seen(String s) { return s.replaceAll("^[\\u200B\\u200E\\u200F\\u2060\\uFEFF]+|[\\u200B\\u200E\\u200F\\u2060\\uFEFF]+$", ""); }

    private String ownText = "";                           // what Talkpoint put in a box last, so it's surely no grey placeholder

    /** What's really in a box, without its grey placeholder, which many apps report as if somebody had typed it. */
    private String real(AccessibilityNodeInfo f) {
        String t = seen(str(f.getText()));
        if (t.isEmpty() || f.isShowingHintText()) return "";
        if (t.equals(seen(ownText))) return t;
        if (t.contentEquals(str(f.getHintText())) || t.contentEquals(str(f.getContentDescription()))) return "";
        int a = f.getTextSelectionStart(), b = f.getTextSelectionEnd();
        return (a < 0 || a == 0 && b == 0) && t.length() <= 80 && !t.contains("\n") && !f.isPassword() ? "" : t;
    }

    // ------------------------------------------------------------------ recording

    private Recorder rec;
    private Catcher catcher;
    private boolean paused, quiet;                         // quiet: in an app nothing is written down in
    private String wanted = "";                            // the name, when it was said at the start
    private long startedAt, touchedAt, ownAt, outsideAt, backAt, launchedAt;
    private Scene seen;
    private Scene.Thing under;
    private int missed;                                    // touches that went past the window, because they came too soon after the one before
    private long lostAt;
    private final Trail trail = new Trail();               // the pages they came through
    private final List<Scene.Thing> owed = new ArrayList<>();     // what was tapped just now: the app may say so in a moment, and that's no other tap
    private int owedStep;                                  // how many steps there were after the last of them
    private long owedAt;

    boolean recording() { return rec != null; }
    boolean paused() { return rec != null && paused; }
    int steps() { return rec == null ? 0 : rec.size(); }

    /** What stays at the top for as long as it's on, so that nobody records anything without knowing. */
    String label() { return rec == null ? "" : paused ? "Recording paused" : rec.size() == 0 ? "Recording" : "Recording · " + rec.size(); }

    private String shown = "";
    private void count() { if (!label().equals(shown)) host.shows(shown = label()); }

    void start(String name) {
        if (rec != null) { host.say("Already recording. Say “stop recording” when you're done"); return; }
        if (locked()) { host.say("Unlock the phone first"); return; }
        if (unnamed != null) keep(free(s), unnamed);
        if (replay.on()) stopReplay("");
        host.stopOthers();
        wanted = name;
        paused = quiet = false;
        missed = 0;
        lostAt = 0;
        owed.clear();
        trail.clear();
        startedAt = now();
        touchedAt = ownAt = outsideAt = backAt = launchedAt = 0;
        boxText = null;
        rec = new Recorder(s.getPackageName(), this::launcher, RecordMode::off);
        String f = front();
        rec.begin(f, host.called(f), now());
        listen(true);
        cover();
        host.changed();
        Log.i(TAG, "recording: on");
        host.say("Recording" + (name.isEmpty() ? "" : " “" + name + "”") + ". Do it once, one touch after the other. Say “stop recording” when you're done, or hold the red mark");
        soon(400);
        main.postDelayed(watch, 900);
    }

    /** Clicks, typing and windows are only reported while something is being recorded. */
    private void listen(boolean on) {
        try {
            AccessibilityServiceInfo i = s.getServiceInfo();
            if (i == null) return;
            i.eventTypes = on ? i.eventTypes | EVENTS : AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            s.setServiceInfo(i);
        } catch (RuntimeException e) { Log.i(TAG, "recording: " + e); }
    }

    private void cover() {
        if (catcher != null || rec == null || paused || quiet) return;
        WindowManager wm = s.getSystemService(WindowManager.class);
        try { catcher = new Catcher(s, wm, Catcher.free(s, wm, keys()), touches); host.raise(); }
        catch (RuntimeException e) { Log.w(TAG, "recording without its window: " + e); catcher = null; }
    }

    private void uncover() { if (catcher != null) { catcher.remove(); catcher = null; } }

    private int keys() {
        int h = s.screen().height(), top = -1;
        Rect b = new Rect();
        for (AccessibilityWindowInfo w : s.getWindows()) if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) { w.getBoundsInScreen(b); if (!b.isEmpty() && b.top > h / 5) top = top < 0 ? b.top : Math.min(top, b.top); }
        return top;
    }

    private boolean locked() { return s.getSystemService(KeyguardManager.class).isKeyguardLocked(); }

    /** Until something reaches the app, what changes in its boxes is the app's own doing. */
    private boolean settling() { return now() - Math.max(touchedAt, ownAt) < 700; }

    /** The keyboard was touched since the app was. */
    private boolean keyed() { return outsideAt > Math.max(touchedAt, ownAt); }

    private final Catcher.Host touches = new Catcher.Host() {
        @Override public void down(int x, int y) {
            long t = now();
            try { seen = scene(); under = seen.at(x, y); written(seen); } catch (RuntimeException e) { Log.i(TAG, "recording: " + e); seen = null; under = null; }
            Log.i(TAG, "recording: looked in " + (now() - t) + " ms");
        }
        @Override public boolean tap(int x, int y, int ms, boolean hold) {
            if (key(y)) return true;
            // Held on the red mark: that's the end of it. A tap there is for the app below.
            if (hold && host.mark().contains(x, y)) { main.post(() -> stop(wanted)); return false; }
            touchedAt = now();
            if (seen == null || rec == null || mine(x, y)) return true;
            String app = under != null && !under.app.isEmpty() ? under.app : seen.front;
            if (!hold && under != null && launcher(app)) {               // an icon: the app is opened at its first page, now and when it's done again
                String a = host.appOf(seen.name(under));
                if (a != null) { open(a); return false; }
            }
            Log.i(TAG, "recording: step " + (rec.size() + 1) + (hold ? " hold " : " tap ") + Private.of(under == null ? "a spot" : seen.name(under)));
            if (now() - owedAt > 1500) owed.clear();
            if (rec.touch(hold ? Recording.Do.HOLD : Recording.Do.TAP, seen, under, x, y, ms, host.called(app), now()) && under != null) owed.add(under);
            owedAt = now();
            owedStep = rec.size();
            count();
            return true;
        }
        @Override public boolean drag(int[] path, int ms) {
            if (key(path[1])) return true;
            touchedAt = now();
            owed.clear();
            if (seen == null || rec == null || mine(path[0], path[1])) return true;
            String app = under != null && !under.app.isEmpty() ? under.app : seen.front;
            // In the recent apps: flicked away means closed.
            if (launcher(app) && path[path.length - 1] - path[1] < -seen.height / 8 && Math.abs(path[path.length - 2] - path[0]) < seen.height / 8) {
                Scene.Thing card = card(seen, path[0], path[1]);
                String a = card == null ? null : host.appOf(seen.name(card));
                if (a != null) { rec.close(a, host.called(a), now()); Log.i(TAG, "recording: closed an app"); return true; }
            }
            rec.drag(seen, path, ms, host.called(app), now());
            Log.i(TAG, "recording: step " + rec.size() + " moved");
            count();
            return true;
        }
        @Override public void taken(int x, int y) {
            touchedAt = 0;
            if (rec == null || seen == null) return;
            Rect scr = s.screen();
            float edge = 48 * s.getResources().getDisplayMetrics().density;
            if (y > scr.height() - edge) { rec.left(); outsideAt = 0; soon(900); return; }
            if (x > edge && x < scr.width() - edge) return;
            back(seen.keys >= 0, seen);
        }
        @Override public void elsewhere(boolean lost) {
            outsideAt = now();
            if (lost && rec != null && now() - touchedAt < 600 && !keysWere) { missed++; lostAt = now(); Log.i(TAG, "recording: a touch was too quick"); }
        }
        @Override public void passed(boolean whole) {
            // The app never got that tap, so it isn't a step.
            if (!whole && rec != null && !owed.isEmpty()) {
                if (rec.size() == owedStep) rec.undo();
                owed.remove(owed.size() - 1);
                missed = Math.max(1, missed);
                Log.i(TAG, "recording: that one didn't get there");
            }
            if (onKey) { outsideAt = now(); onKey = false; } else touchedAt = now();
            soon(650);
        }
    };

    /** Back was pressed, or swiped. Whether it did anything shows a moment later. */
    private void back(boolean keys, Scene before) {
        backAt = now();
        final int n = rec.size();
        rec.back(keys, now());
        Log.i(TAG, "recording: step " + rec.size() + (keys ? " and only the keyboard went away" : " back"));
        final Recorder r = rec;
        final long was = before == null ? 0 : before.print();
        if (!keys && before != null && r.size() > n) main.postDelayed(() -> { if (rec == r && r.size() == n + 1 && scene().print() == was) { r.undo(); Log.i(TAG, "recording: back did nothing"); } }, 700);
        soon(500);
    }

    private boolean onKey;                                 // the keyboard has only just come up, and the window still lay over it

    private boolean key(int y) {
        onKey = seen != null && seen.keys >= 0 && y >= seen.keys;
        if (onKey) { outsideAt = now(); owed.clear(); place(); }
        return onKey;
    }

    /** Touches that aren't for the app: on a locked phone, during a call. */
    private boolean mine(int x, int y) { return paused || locked() || host.busyCalling() || under != null && (under.app.equals(s.getPackageName()) || Recorder.passing(under.app)); }

    /** The card of an app in the recent apps. */
    private static Scene.Thing card(Scene c, int x, int y) {
        Scene.Thing best = null;
        for (Scene.Thing t : c.all) if (t.has(x, y) && t.up >= 0 && t.height() > 0.3 * c.height && !c.name(t).isEmpty() && (best == null || t.area() < best.area())) best = t;
        return best;
    }

    /** Opens an app that was picked by the person, from its first page the first time. */
    private void open(String app) {
        launchedAt = ownAt = now();
        trail.left(now());
        boolean fresh = rec.open(app, host.called(app), now());
        Log.i(TAG, "recording: step " + rec.size() + " open " + app);
        host.launch(app, fresh);
        soon(900);
    }

    // ---- looking again when something changed

    private final Runnable look = this::look;

    private void soon(long ms) { if (rec == null) return; main.removeCallbacks(look); main.postDelayed(look, ms); }

    private void look() {
        if (rec == null) return;
        if (locked()) { if (!paused) { uncover(); quiet = false; } return; }
        cover();
        String f = front();
        if (f.isEmpty() || f.equals(s.getPackageName())) { place(); return; }
        // An app that has just been opened takes a while to come up. Until then the home screen is still there, and nobody went back to it.
        if (launcher(f) && now() - launchedAt < 8000 && Math.max(touchedAt, outsideAt) <= launchedAt) { place(); soon(500); return; }
        boolean q = off(f);
        if (q != quiet) {
            quiet = q;
            Log.i(TAG, "recording: " + (q ? "not in this app" : "goes on"));
            if (q) { uncover(); host.say("I don't record in payment and security apps. That part stays yours"); } else { cover(); host.say("Recording again"); }
        }
        if (!paused && rec.front(f, host.called(f), now())) { launchedAt = ownAt = now(); trail.left(now()); Log.i(TAG, "recording: step " + rec.size() + " open " + f); host.launch(f, true); soon(900); }
        place();
        Scene c = scene();
        entered(c);
        rebase(c);
        pages(c);
        count();
    }

    /** Back by a swipe that the phone keeps to itself: the page from before is there again, and nothing was touched. */
    private void pages(Scene c) {
        if (paused || quiet || locked() || host.busyCalling()) return;
        if (Recorder.passing(c.front)) return;
        if (launcher(c.front)) { trail.left(now()); return; }
        if (!trail.seen(c, now(), Math.max(Math.max(touchedAt, ownAt), Math.max(Math.max(outsideAt, launchedAt), backAt)))) return;
        rec.backTo(trail.marks(), trail.far(), now());
        Log.i(TAG, "recording: step " + rec.size() + " back, seen by the page");
    }

    private void place() { if (catcher != null) catcher.place(Catcher.free(s, s.getSystemService(WindowManager.class), keys())); }

    /** Now and then, because not every change is reported. */
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (rec == null) return;
            if (now() - startedAt > LONGEST || rec.full()) { host.say("That's long enough"); stop(wanted); return; }
            place();
            if (catcher == null && !paused && !quiet && !locked()) soon(0);                       // unlocked again
            if (!paused && now() - touchedAt > 1500 && now() - launchedAt > 2500) {
                String f = front();
                if (!f.isEmpty() && !f.equals(last)) { last = f; soon(0); }
                else if (!quiet && !f.isEmpty() && !launcher(f) && !locked()) pages(scene());          // many apps turn their own pages without telling Android
            }
            if (missed > 0 && now() - touchedAt > 1500) { host.say("A touch was too quick for me. Check that step, or say “undo that” and do it again"); missed = 0; }
            main.postDelayed(this, 900);
        }
    };
    private String last = "";

    void event(AccessibilityEvent e) {
        if (rec == null || paused) return;
        String from = str(e.getPackageName());
        switch (e.getEventType()) {
            case AccessibilityEvent.TYPE_VIEW_CLICKED: case AccessibilityEvent.TYPE_VIEW_LONG_CLICKED: clicked(e, from); break;
            case AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED: if (!from.equals(s.getPackageName()) && !quiet) typing(e); break;
            case AccessibilityEvent.TYPE_WINDOWS_CHANGED: place(); soon(300); break;        // the keyboard has come up: the next touch is most likely a key
            case AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED: soon(300); break;
            default:
        }
    }

    /** An app says that something was tapped. That only counts for touches this didn't see: the phone's own buttons, and one that was too quick. */
    private void clicked(AccessibilityEvent e, String from) {
        AccessibilityNodeInfo n = e.getSource();
        if (from.equals("com.android.systemui")) {
            String id = n == null ? "" : Spot.shortId(n.getViewIdResourceName());
            if (id.equals("back")) { back(keys() >= 0 || now() - outsideAt < 400 && keysWere, null); return; }
            if (id.equals("home") || id.equals("home_button")) { rec.left(); soon(500); return; }
            if (id.equals("recent_apps")) { rec.left(); soon(700); return; }
        }
        if (n == null || quiet || locked() || from.equals(s.getPackageName())) return;
        for (int i = 0; i < owed.size(); i++) if (n.equals(owed.get(i).node)) { owed.remove(i); return; }       // its answer to a touch that was passed on
        if (now() - lostAt > 1200 && (settling() || now() - outsideAt > 500)) return;
        Scene c = scene();
        for (Scene.Thing t : c.all) if (n.equals(t.node)) {
            Log.i(TAG, "recording: step " + (rec.size() + 1) + ", seen by the app");
            missed = Math.max(0, missed - 1);
            touchedAt = now();
            rec.touch(e.getEventType() == AccessibilityEvent.TYPE_VIEW_CLICKED ? Recording.Do.TAP : Recording.Do.HOLD, c, t, t.cx(), t.cy(), 0, host.called(from), now());
            soon(650);
            return;
        }
    }

    // ---- typing

    private Spot box;                                      // the text box that's being typed in, and what was in it before
    private String boxText;
    private boolean typed, keysWere;

    private Spot boxOf(Scene.Thing t, Scene c) { return c.spot(t, t.cx(), t.cy()); }

    private static boolean same(Spot a, Spot b) { return a != null && b != null && a.app.equals(b.app) && a.id.equals(b.id) && (a.label.equals(b.label) || !a.id.isEmpty()) && Math.abs(a.y - b.y) < 0.12; }

    private static Scene.Thing focused(Scene c) { for (Scene.Thing t : c.all) if (t.box && t.focus && !t.app.isEmpty()) return t; return null; }

    /** What's in the box right now is where typing begins. */
    private void rebase(Scene c) {
        Scene.Thing t = focused(c);
        keysWere = c.keys >= 0;
        if (t == null) { box = null; boxText = null; typed = false; return; }
        Spot b = boxOf(t, c);
        if (!same(b, box)) { box = b; boxText = t.text; typed = false; }
        else if (!keyed() && !t.text.equals(boxText)) { boxText = t.text; typed &= !t.text.isEmpty(); }        // the app did that
    }

    private void typing(AccessibilityEvent e) {
        AccessibilityNodeInfo n = e.getSource();
        if (n == null || !n.isEditable()) return;
        Scene c = scene();
        Scene.Thing t = null;
        for (Scene.Thing x : c.all) if (x.box && n.equals(x.node)) t = x;
        if (t == null || off(t.app)) return;
        Spot b = boxOf(t, c);
        String text = t.text;
        if (!same(b, box)) { box = b; boxText = keyed() ? "" : text; typed = false; }
        if (!keyed() && (settling() || text.isEmpty())) { boxText = text; typed &= !text.isEmpty(); return; }     // the app did that: a suggestion was tapped, or the message was sent
        if (text.equals(boxText)) return;
        // Everything gone at once, and a key was the last thing touched: that key was enter.
        if (text.isEmpty() && boxText != null && boxText.length() >= 2 && typed && keyed() && now() - outsideAt < 1200) { boxText = ""; typed = false; rec.enter(true, now()); Log.i(TAG, "recording: step " + rec.size() + " enter"); return; }
        put(b, t, text);
    }

    private void put(Spot b, Scene.Thing t, String text) {
        boolean secret = Recorder.secret(t.secret, b.label, b.id);
        if (secret) b.label = b.label.isEmpty() ? "Password" : b.label;
        rec.typed(b, secret ? "" : text, secret, host.called(b.app), now());
        box = b;
        boxText = text;
        typed = true;
        Log.i(TAG, "recording: step " + rec.size() + " typing");
    }

    /** Before the next touch: something was typed that wasn't reported. */
    private void written(Scene c) {
        if (rec == null || quiet || settling() && !keyed()) return;
        Scene.Thing t = focused(c);
        if (t == null || off(t.app)) return;
        Spot b = boxOf(t, c);
        if (same(b, box) && boxText != null && !t.text.equals(boxText) && !t.text.isEmpty()) put(b, t, t.text);
    }

    /** Typed, then a key, and now the box has gone or let go of the keyboard: that key was enter, or search. */
    private void entered(Scene c) {
        if (!typed || box == null || !keyed() || backAt > outsideAt || now() - outsideAt > 3000 || c.keys >= 0) return;
        Scene.Thing t = focused(c);
        if (t != null && same(boxOf(t, c), box) && t.text.equals(boxText)) return;              // only the keyboard was put away
        typed = false;
        rec.enter(false, now());
        Log.i(TAG, "recording: step " + rec.size() + " enter");
    }

    // ---- by voice while it's recording

    private int said;                                      // steps that came of what's being said right now
    private boolean saying, sayingSlowly, whole;

    /** A command is about to be carried out. */
    void before() { said = 0; whole = false; saying = rec != null && !paused; }

    /** It's a request with several steps of its own, so the sentence is the step and not what it's made of. */
    void sentence() { if (saying) whole = true; }

    /** Commands that only move Talkpoint's own marks about. */
    private static final java.util.regex.Pattern OWN = java.util.regex.Pattern.compile("(?:show |hide )?(?:numbers|labels|grid|cursor)|cancel|never mind|done|help|what can i say|stop listening|go to sleep|sleep|(?:pause|turn off|mute|unmute) .*|microphone off|(?:move |go )?(?:cursor |pointer )?(?:up|down|left|right)(?: .*)?|clear");

    /** It was carried out. When it came down to taps and the like, those are the steps. Of typing, it's what's in the box in the end. Otherwise the sentence itself is one. */
    void after(String words, boolean understood, boolean dictated) {
        boolean was = saying;
        saying = false;
        if (!was || rec == null || said > 0 || !understood || dictated || host.typing(words)) { whole = false; return; }
        OneShot o = OneShot.parse(words, host.world());
        whole = false;
        if (o == null && !OneShot.everyday(words) && (!host.plain(words) || OWN.matcher(Fuzzy.normalize(words)).matches())) return;
        List<String> all = o != null && o.kind == OneShot.Kind.STEPS ? o.steps : java.util.Collections.singletonList(words);
        if (o != null && NOT_STEPS.contains(o.kind)) return;
        for (String x : all) rec.said(x, now());
        ownAt = now();
        sayingSlowly = true;
        main.postDelayed(this::saidDone, 800);
        Log.i(TAG, "recording: step " + rec.size() + " spoken");
    }

    private static final Set<OneShot.Kind> NOT_STEPS = java.util.EnumSet.of(OneShot.Kind.CLOSE_APP, OneShot.Kind.RECORD, OneShot.Kind.RECORD_STOP, OneShot.Kind.RECORDINGS, OneShot.Kind.RECORD_FORGET, OneShot.Kind.RECORD_NAME, OneShot.Kind.REPLAY, OneShot.Kind.UNDO, OneShot.Kind.AGAIN, OneShot.Kind.HISTORY,
            OneShot.Kind.WRONG, OneShot.Kind.TEACH, OneShot.Kind.FORGET, OneShot.Kind.LIST, OneShot.Kind.CONTROLS, OneShot.Kind.FEATURE, OneShot.Kind.IMPORTANT, OneShot.Kind.NOTHING, OneShot.Kind.PANIC, OneShot.Kind.CLASS);

    private void saidDone() { if (sayingSlowly && !host.idle()) { main.postDelayed(this::saidDone, 400); return; } sayingSlowly = false; ownAt = now(); soon(600); }

    private boolean listens() { return rec != null && !paused && !quiet && !sayingSlowly && !whole && !replay.on(); }

    /** Talkpoint is about to tap something that was named or picked by its number. */
    void acts(AccessibilityNodeInfo n, Rect at, TalkService.Action a) {
        if (!listens()) return;
        Scene c = scene();
        written(c);
        Scene.Thing t = null;
        if (n != null) for (Scene.Thing x : c.all) if (n.equals(x.node)) t = x;
        if (t == null) t = c.at(at.centerX(), at.centerY());
        if (t != null && (t.app.equals(s.getPackageName()) || Recorder.secret(t.secret, "", ""))) return;
        said++;
        ownAt = now();
        rec.touch(a == TalkService.Action.LONG ? Recording.Do.HOLD : a == TalkService.Action.DOUBLE ? Recording.Do.DOUBLE : Recording.Do.TAP, c, t, at.centerX(), at.centerY(), 900, host.called(t == null ? c.front : t.app), now());
        Log.i(TAG, "recording: step " + rec.size() + " by voice");
        soon(700);
    }

    /** "Scroll down": like a finger that moved the other way. */
    void scrolls(float x1, float y1, float x2, float y2, long ms) {
        if (!listens()) return;
        Scene c = scene();
        said++;
        ownAt = now();
        rec.drag(c, new int[] {Math.round(x1), Math.round(y1), Math.round(x2), Math.round(y2)}, (int) ms, host.called(c.front), now());
    }

    void presses(int action) {
        if (!listens()) return;
        said++;
        ownAt = now();
        switch (action) {
            case AccessibilityService.GLOBAL_ACTION_BACK: rec.back(keys() >= 0, now()); break;
            default: said--; return;                        // "take screenshot" is a step as it was said
            case AccessibilityService.GLOBAL_ACTION_HOME: case AccessibilityService.GLOBAL_ACTION_RECENTS: rec.left(); break;
            case AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS: case AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS: rec.shade(now()); break;
        }
        soon(700);
    }

    void enters() {
        if (!listens()) return;
        said++;
        ownAt = now();
        written(scene());
        final Spot b = box;
        final String was = boxText;
        rec.enter(b != null && was != null && !was.isEmpty() && Recording.writes(b), now());
        soon(700);
    }

    /** "Open WhatsApp". True when it has been opened from here, at its first page. */
    boolean opens(String app) {
        if (!listens()) return false;
        said++;
        open(app);
        return true;
    }

    /** "Close WhatsApp". */
    void closes(String app, Runnable then) {
        if (rec != null && !paused) { rec.close(app, host.called(app), now()); ownAt = now(); sayingSlowly = true; }
        close(app, "", ok -> { sayingSlowly = false; ownAt = now(); soon(700); then.run(); });
    }

    // ------------------------------------------------------------------ the end of it, and its name

    private Recording unnamed;                             // done, and waiting for a name
    private long namingUntil;
    private final Runnable noName = this::noName;

    private void noName() { if (unnamed != null) keep(free(s), unnamed); }

    boolean naming() { return unnamed != null && now() < namingUntil; }

    void pause(boolean on) {
        if (rec == null) return;
        if (on == paused) { host.say(on ? "It's paused already" : "It's recording"); return; }
        paused = on;
        if (on) uncover(); else { cover(); boxText = null; box = null; soon(300); }
        host.changed();
        host.say(on ? "Recording paused. Say “resume recording” to go on" : "Recording again");
    }

    void undoStep() {
        if (rec == null) return;
        String was = rec.undo();
        count();
        host.say(was == null ? "There's no step yet" : "Taken back: " + was);
    }

    void drop() {
        if (rec == null) return;
        end();
        host.say("Recording thrown away");
    }

    private void end() {
        rec = null;
        paused = quiet = sayingSlowly = whole = false;
        uncover();
        main.removeCallbacks(look);
        main.removeCallbacks(watch);
        host.changed();                                    // before the next line, because number mode puts back what was reported before it
        listen(false);
        Log.i(TAG, "recording: off");
    }

    void stop(String name) {
        if (rec == null) return;
        try { if (!paused && !quiet && !locked()) written(scene()); } catch (RuntimeException e) { Log.i(TAG, "recording: " + e); }
        String n = name.isEmpty() ? wanted : name;
        Recording r = rec.finish(n, System.currentTimeMillis());
        end();
        if (r.steps.isEmpty()) { host.say("Nothing was recorded"); return; }
        if (n.isEmpty()) { askName(r, "What should I call it?"); return; }
        called(r, n);
    }

    private void askName(Recording r, String say) {
        unnamed = r;
        namingUntil = now() + NAMING;
        host.window(NAMING);
        host.turn();
        host.say(say);
        Buzz.waiting(s);
        main.removeCallbacks(noName);
        main.postDelayed(noName, NAMING);
    }

    private static String free(Context c) { for (int i = 1; ; i++) if (get(c, "recording " + i) == null) return "recording " + i; }

    private void called(Recording r, String name) {
        if (Recording.key(name).isEmpty()) { askName(r, "Say its name again"); return; }
        if (get(s, name) != null) {
            unnamed = null;
            main.removeCallbacks(noName);
            host.ask("Replace “" + get(s, name).name + "”?", "There's a recording with that name already", "Replace", () -> keep(name, r), () -> main.postDelayed(() -> askName(r, "What should I call it then?"), 300), "Not replaced");
            return;
        }
        keep(name, r);
    }

    private void keep(String name, Recording r) {
        main.removeCallbacks(noName);
        unnamed = null;
        r.name = name;
        final Recording old = get(s, name);
        put(s, r);
        host.undo("the recording “" + name + "”", () -> { if (old == null) remove(s, name); else put(s, old); });
        Log.i(TAG, "recording saved: " + r.steps.size() + " steps");
        for (Recording.Step x : r.steps) Log.i(TAG, "recorded " + Private.of(x.toString()));
        host.turn();
        host.say("Saved “" + name + "”, " + r.size() + ". Say “commit " + name + "” to do it again");
    }

    /**
     * Something was said while a name is wanted, or while something is being done again. True when that's what it was about.
     */
    boolean said(String words, OneShot.World w) {
        String t = Fuzzy.normalize(words);
        if (unnamed != null) {
            if (!naming()) return false;
            if (t.matches("(?:cancel|discard|delete|throw away|forget|drop|don't save)(?: it| that| the recording| recording)?")) { unnamed = null; main.removeCallbacks(noName); host.say("Recording thrown away"); return true; }
            if (RecordSay.noName(words)) { keep(free(s), unnamed); return true; }
            called(unnamed, RecordSay.name(words));
            return true;
        }
        if (!replay.on()) return false;
        if (t.matches("(?:no |okay |please )?(?:stop|cancel|end|quit|abort|enough|leave it|never mind|wait|ruko)(?: it| that| now| please| recording| the recording| everything)*")) { stopReplay("Stopped"); return true; }
        if (replay.waits()) {
            if (t.matches("(?:okay |ok |yes )?(?:go on|continue|carry on|next|next step|proceed|resume|done|i did it|i have done it|i'm done|did it|it's done|go ahead|skip|skip it|skip that)(?: now| please)?")) { replay.goOn(); return true; }
            if (t.matches("(?:try|look|do it|do that) again|retry|again|once more")) { replay.again(); return true; }
            return false;                                  // the person may need Talkpoint for that step
        }
        Log.i(TAG, "something else was said while a recording is being done");
        host.say("Still doing “" + replay.name() + "”. Say “stop” to end it");
        return true;
    }

    // ------------------------------------------------------------------ doing it again

    boolean replaying() { return replay.on(); }
    boolean replayWaits() { return replay.waits(); }

    void play(String name) {
        Recording r = get(s, name);
        if (r == null) { host.say("There's no recording called “" + name + "”"); return; }
        if (rec != null) { host.say("Stop recording first"); return; }
        if (locked()) { host.say("Unlock the phone first"); return; }
        host.stopOthers();
        Log.i(TAG, "recording: doing " + Private.of(r.name) + " again");
        replay.begin(r);
        host.changed();
    }

    void stopReplay(String say) {
        if (!replay.on()) return;
        replay.stop();
        host.changed();
        Log.i(TAG, "recording: stopped");
        if (!say.isEmpty()) host.say(say);
    }

    private static AccessibilityNodeInfo node(Scene.Thing t) { return t == null ? null : (AccessibilityNodeInfo) t.node; }

    private void gesture(Path p, int ms, boolean twice) {
        GestureDescription.Builder g = new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(p, 0, ms));
        if (twice) g.addStroke(new GestureDescription.StrokeDescription(p, 140, ms));
        final GestureDescription one = g.build();
        host.through(ms + (twice ? 200 : 60), () -> { if (!s.dispatchGesture(one, null, null)) Log.i(TAG, "recording: a touch didn't go through"); });
    }

    private static Path line(int... xy) {
        Path p = new Path();
        p.moveTo(xy[0], xy[1]);
        for (int i = 2; i + 1 < xy.length; i += 2) p.lineTo(xy[i], xy[i + 1]);
        return p;
    }

    private final Replay replay = new Replay(new Replay.Hands() {
        @Override public Scene scene() { return RecordMode.this.scene(); }
        @Override public long now() { return SystemClock.uptimeMillis(); }
        @Override public void later(long ms, Runnable r) { main.postDelayed(() -> { try { r.run(); } catch (RuntimeException e) { Log.w(TAG, "recording: ", e); stopReplay("That didn't work: " + e.getMessage()); } }, ms); }
        @Override public void say(String words) { host.say(words); }
        @Override public void log(String words) { Log.i(TAG, words.startsWith("something in the way") ? "recording: something in the way" : "recording: " + words); }
        @Override public boolean open(String app, boolean fresh) { return host.launch(app, fresh); }
        @Override public void touch(Recording.Do how, int x, int y, int ms) { gesture(line(x, y), how == Recording.Do.HOLD ? Math.max(650, ms) : 45, how == Recording.Do.DOUBLE); }
        @Override public void drag(int[] path, int ms) { gesture(line(path), ms, false); }
        @Override public void scroll(Scene.Thing list, String way) {
            Rect r = s.screen();
            if (list != null) r = new Rect(list.left, list.top, list.right, list.bottom); else r.inset(0, r.height() / 8);
            int keys = keys(), x = r.centerX(), y = r.centerY();
            if (keys >= 0) r.bottom = Math.min(r.bottom, keys);
            int a = r.top + Math.round(r.height() * 0.74f), b = r.top + Math.round(r.height() * 0.30f), l = r.left + Math.round(r.width() * 0.82f), m = r.left + Math.round(r.width() * 0.18f);
            int[] p = way.equals("down") ? new int[] {x, a, x, b} : way.equals("up") ? new int[] {x, b, x, a} : way.equals("right") ? new int[] {l, y, m, y} : new int[] {m, y, l, y};
            gesture(line(p), way.equals("down") || way.equals("up") ? 420 : 220, false);
        }
        @Override public boolean write(Scene.Thing box, String text) {
            AccessibilityNodeInfo n = node(box);
            if (n == null) return false;
            n.refresh();
            if (!n.isFocused()) { n.performAction(AccessibilityNodeInfo.ACTION_FOCUS); n.performAction(AccessibilityNodeInfo.ACTION_CLICK); }
            ownText = text;
            return s.setText(n, text);
        }
        @Override public void enter() { s.enter(); }
        @Override public void back() { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); }
        @Override public void home() { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME); }
        @Override public void shade(boolean settings) { s.performGlobalAction(settings ? AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS : AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS); }
        @Override public void close(String app, String called, java.util.function.Consumer<Boolean> done) { RecordMode.this.close(app, called, done); }
        @Override public void command(String words) { host.command(words); }
        @Override public boolean idle() { return host.idle(); }
        @Override public void ask(String title, String detail, String yes, Runnable go, Runnable no) { host.ask(title, detail, yes, go, no, "Not done"); }
        @Override public void countdown(String what, Runnable go) { s.countdown(what, go); }
        @Override public boolean held(String what, String detail) { return TestRun.held(s, what, detail); }
        @Override public boolean offLimits(String app) { return Guard.app(app) != null; }
        @Override public String called(String app) { return host.called(app); }
        @Override public void ended(boolean done, String words) {
            host.changed();
            host.turn();
            host.say(words);
            if (done) Buzz.done(s); else Buzz.missed(s);
        }
    });

    /** Leaves an app and takes it out of the recent apps, the way a finger does it. */
    void close(String app, String called, java.util.function.Consumer<Boolean> done) {
        final String name = called.isEmpty() ? host.called(app) : called;
        s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS);
        main.postDelayed(() -> flick(app, name, now(), done), 1000);
    }

    private void flick(String app, String name, long since, java.util.function.Consumer<Boolean> done) {
        Scene c = scene();
        Scene.Thing best = null;
        for (Scene.Thing t : c.all) {
            if (t.up < 0 || t.height() < 0.25 * c.height || t.width() < 0.25 * c.width || app.equals(t.app)) continue;
            if (Spot.alike(name, c.name(t)) >= 0.9 && (best == null || t.area() < best.area())) best = t;
        }
        if (best == null && now() - since < 2500) { main.postDelayed(() -> flick(app, name, since, done), 400); return; }      // the list of them is still coming up
        if (best == null) Log.i(TAG, "close: it isn't in the recent apps");
        else gesture(line(best.cx(), best.cy(), best.cx(), Math.max(1, best.cy() - Math.round(c.height * 0.42f))), 170, false);
        final boolean found = best != null;
        main.postDelayed(() -> { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME); main.postDelayed(() -> done.accept(found), 500); }, found ? 750 : 100);
    }

    // ------------------------------------------------------------------ the rest

    /** The screen went off or came back. Nothing is recorded in between, and nothing goes on by itself. */
    void screen(boolean off) {
        if (off) { stopReplay(""); uncover(); if (unnamed != null) keep(free(s), unnamed); }
        else if (rec != null) { soon(1200); main.removeCallbacks(watch); main.postDelayed(watch, 1500); }
    }

    /** One of Talkpoint's own gestures is on its way: how long to wait until the window that catches touches is out of the way. */
    long aside(long ms) {
        if (catcher == null) return 0;
        ownAt = now();
        catcher.letThrough(80 + ms + 150);
        return 80;
    }

    void close() {
        if (rec != null) {                                 // Talkpoint is being turned off in the middle of it: what there is isn't lost
            Recording r = rec.finish("", System.currentTimeMillis());
            end();
            if (r.steps.size() > 1) { r.name = wanted.isEmpty() ? free(s) : wanted; if (get(s, r.name) == null) put(s, r); }
        }
        replay.stop();
        main.removeCallbacks(noName);
        unnamed = null;
    }

    /** For tests: where something is on the screen, the steps of a recording, or what's going on. */
    String test(String where, String steps) {
        if (steps != null) {
            Recording r = get(s, steps);
            StringBuilder b = new StringBuilder("steps");
            if (r != null) for (Recording.Step x : r.steps) b.append(" | ").append(Recording.say(x));
            return b.toString();
        }
        if (where == null) return state();
        Scene c = scene();
        for (String w : where.split("\\|")) for (Scene.Thing t : c.all) if (t.up >= 0 && !t.box && Spot.alike(w, c.name(t)) >= 0.99 && c.at(t.cx(), t.cy()) != null) return "at " + t.cx() + " " + t.cy() + " is " + w;
        for (String w : where.split("\\|")) if (w.equals("box")) for (Scene.Thing t : c.all) if (t.box) return "at " + t.cx() + " " + t.cy() + " is box";
        return "at nowhere, front " + c.front + ", " + c.all.size() + " things";
    }

    private String state() { return "recording=" + (rec != null) + " paused=" + paused + " steps=" + steps() + " window=" + (catcher != null) + " naming=" + naming() + " replaying=" + replay.on() + " waits=" + replay.waits() + " saved=" + names(s).size(); }
}
