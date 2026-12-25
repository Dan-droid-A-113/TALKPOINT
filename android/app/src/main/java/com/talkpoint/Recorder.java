package com.talkpoint;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Turns what the person does, touch by touch, into steps that can be done again. Finding an app on the home screen becomes
 * "open the app", five flicks become "scroll down", and typing becomes the words that were there in the end. Passwords and
 * payment apps are never written down: those steps stay the person's own.
 *
 * [feature: record action] Plain Java, so it can be tested on a computer. RecordMode tells it what happens.
 */
final class Recorder {

    static final String PASSWORD = "type your password or code", PAYMENT = "pay in ";

    private static final java.util.regex.Pattern SECRET = java.util.regex.Pattern.compile("(?:.* )?(?:password|passcode|passwort|m?pin(?! ?code)|upi pin|otp|one time password|cvv|cvc|card number|debit card|credit card|expiry|security code|verification code|aadhaar(?: number)?|pan number)(?: .*)?");

    /** A box for something that must not be written down. A postal "PIN code" isn't one. */
    static boolean secret(boolean password, String label, String id) { return password || SECRET.matcher(Spot.plain(label, true)).matches() || SECRET.matcher(Spot.plain(id.replace('_', ' '), true)).matches(); }

    private final Predicate<String> launcher, off;       // home screens, and the apps nothing is written down in
    private final String own;
    private final List<Recording.Step> steps = new ArrayList<>();
    private final Set<String> opened = new HashSet<>();
    private String cur = "";                              // the app the last step was in, "" on the home screen
    private boolean chose;                                // the person went somewhere else by themselves: home, or to another app
    private boolean shade;                                // in the notifications
    private long last;

    Recorder(String own, Predicate<String> launcher, Predicate<String> off) { this.own = own; this.launcher = launcher; this.off = off; }

    List<Recording.Step> steps() { return steps; }
    int size() { return steps.size(); }
    boolean full() { return steps.size() >= Recording.MOST - 5; }

    /** Android's own questions, such as "Allow Swiggy to use your location?". They come once and not every time, so answering them isn't a step. */
    static boolean passing(String app) { return app.matches("com\\.(?:google\\.)?android\\.(?:permissioncontroller|packageinstaller)"); }

    private static boolean system(String app) { return app.equals("com.android.systemui"); }
    private boolean home(String app) { return app.isEmpty() || app.equals(own) || launcher.test(app); }
    private Recording.Step newest() { return steps.isEmpty() ? null : steps.get(steps.size() - 1); }

    private Recording.Step add(Recording.Step s, long now) {
        s.gap = last == 0 ? 0 : (int) Math.max(0, Math.min(60_000, now - last));
        last = now;
        steps.add(s);
        return s;
    }

    // ------------------------------------------------------------------ which app

    void begin(String app, String called, long now) {
        last = now;
        if (home(app) || system(app)) { cur = ""; chose = true; return; }
        if (off.test(app)) { yours(PAYMENT + called, now); cur = app; return; }
        Recording.Step s = new Recording.Step(Recording.Do.OPEN);          // it goes on where the app was: not from its first page
        s.app = app;
        s.called = called;
        add(s, now);
        opened.add(app);
        cur = app;
    }

    /** The person opened this app: from the home screen, the recent apps or by voice. True when it should start at its first page, now and later. */
    boolean open(String app, String called, long now) {
        if (home(app) || system(app)) return false;
        // How they found it on the home screen doesn't matter.
        while (newest() != null && (newest().what == Recording.Do.HOME || newest().spot != null && home(newest().spot.app) || newest().maybe)) steps.remove(steps.size() - 1);
        chose = shade = false;
        cur = app;
        if (off.test(app)) { yours(PAYMENT + called, now); return false; }
        Recording.Step n = newest();
        if (n != null && n.what == Recording.Do.OPEN && n.app.equals(app)) return false;
        Recording.Step s = new Recording.Step(Recording.Do.OPEN);
        s.app = app;
        s.called = called;
        s.fresh = opened.add(app);
        add(s, now);
        return s.fresh;
    }

    /** Another app is in front. True when it was opened by the person, for the first time in here, so it should start at its first page. */
    boolean front(String app, String called, long now) {
        if (app.isEmpty() || app.equals(own) || system(app) || app.equals(cur) || passing(app)) return false;
        if (launcher.test(app)) {
            if (cur.isEmpty()) return false;
            cur = "";
            chose = true;
            shade = false;
            if (newest() != null && newest().what != Recording.Do.HOME && newest().what != Recording.Do.CLOSE) add(new Recording.Step(Recording.Do.HOME), now);
            return false;
        }
        if (chose || cur.isEmpty()) return open(app, called, now);
        cur = app;                                                          // the last step led there, and will again
        shade = false;
        if (off.test(app)) yours(PAYMENT + called, now);
        return false;
    }

    /** Gone to the recent apps, or to the app before with a swipe along the bottom. */
    void left() { chose = true; }

    private void yours(String what, long now) {
        if (newest() != null && newest().what == Recording.Do.HAND && newest().text.equals(what)) return;
        Recording.Step s = new Recording.Step(Recording.Do.HAND);
        s.text = what;
        add(s, now);
    }

    /** Nothing is written down in this app. */
    boolean quiet(String app) { return off.test(app); }

    private boolean arrive(String app, String called, long now) {
        if (app.isEmpty() || app.equals(own) || passing(app)) return false;
        if (system(app)) {
            if (!shade) { add(new Recording.Step(Recording.Do.SHADE), now); shade = true; }
            return true;
        }
        if (shade) { shade = false; if (app.equals(cur)) add(new Recording.Step(Recording.Do.BACK), now); }
        front(app, called, now);
        if (app.equals(cur)) chose = false;                                 // whatever they went to do, they're back at it
        return !off.test(app);
    }

    // ------------------------------------------------------------------ touching

    /** A tap, a hold or a double tap. False when it isn't written down. */
    boolean touch(Recording.Do how, Scene scene, Scene.Thing t, int x, int y, int ms, String called, long now) {
        String app = t != null && !t.app.isEmpty() ? t.app : scene.front;
        if (!arrive(app, called, now)) return false;
        Recording.Step s = new Recording.Step(how);
        if (t != null) s.spot = scene.spot(t, x, y);
        else {
            s.spot = new Spot();                                            // nothing there says what it is, so only the place counts
            s.spot.app = app;
            s.spot.x = (float) x / scene.width;
            s.spot.y = (float) y / scene.height;
        }
        if (t != null && t.check && how == Recording.Do.TAP) s.spot.on = t.kind.contains("Radio") || !t.on ? 1 : 0;
        s.maybe = home(app);
        if (how == Recording.Do.HOLD) s.ms = Math.max(600, Math.min(3000, ms));
        Recording.Step n = newest();
        // Two quick taps are a double tap on a picture or a map. On a small button they're two: "+" and "+".
        boolean large = t == null || t.width() > 0.4 * scene.width && t.height() > 0.12 * scene.height;
        if (large && how == Recording.Do.TAP && n != null && n.what == Recording.Do.TAP && now - last < 350 && same(n.spot, s.spot)) { steps.remove(steps.size() - 1); s = copy(Recording.Do.DOUBLE, s); }
        add(s, now);
        return true;
    }

    private static Recording.Step copy(Recording.Do how, Recording.Step from) { Recording.Step s = new Recording.Step(how); s.spot = from.spot; s.maybe = from.maybe; return s; }

    private static boolean same(Spot a, Spot b) {
        return a != null && b != null && a.app.equals(b.app) && a.id.equals(b.id) && a.label.equals(b.label) && Math.abs(a.x - b.x) < 0.03 && Math.abs(a.y - b.y) < 0.03;
    }

    /** A finger that moved: from the first to the last of these points, x and y in a row. False when it isn't written down. */
    boolean drag(Scene scene, int[] path, int ms, String called, long now) {
        int x = path[0], y = path[1], dx = path[path.length - 2] - x, dy = path[path.length - 1] - y;
        Scene.Thing t = scene.at(x, y), list = scene.scrollerAt(x, y);
        String app = t != null && !t.app.isEmpty() ? t.app : scene.front;
        if (!arrive(app, called, now)) return false;
        boolean across = Math.abs(dx) > Math.abs(dy);
        if (list != null) {
            // The page goes the other way than the finger.
            String way = across ? dx < 0 ? "right" : "left" : dy < 0 ? "down" : "up", back = way.equals("down") ? "up" : way.equals("up") ? "down" : way.equals("left") ? "right" : "left";
            Recording.Step n = newest();
            if (n != null && n.what == Recording.Do.SCROLL && n.spot != null && n.spot.app.equals(app)) {
                boolean there = !across || Math.abs(n.spot.y - (float) list.cy() / scene.height) < 0.08;
                if (n.way.equals(way) && there) { n.n = Math.min(99, n.n + 1); last = now; return true; }
                if (n.way.equals(back) && there) { if (--n.n <= 0) steps.remove(steps.size() - 1); last = now; return true; }      // a little too far, and back
            }
            Recording.Step s = new Recording.Step(Recording.Do.SCROLL);
            s.way = way;
            s.spot = new Spot();
            s.spot.app = app;
            s.spot.id = list.id;
            s.spot.x = (float) list.cx() / scene.width;
            s.spot.y = (float) list.cy() / scene.height;
            s.spot.w = (float) list.width() / scene.width;
            s.spot.h = (float) list.height() / scene.height;
            s.maybe = home(app);
            add(s, now);
            return true;
        }
        Recording.Step s = new Recording.Step(Recording.Do.SWIPE);
        s.path = shares(path, scene);
        s.app = app;
        s.ms = Math.max(80, Math.min(2000, ms));
        s.maybe = home(app);
        add(s, now);
        return true;
    }

    /** At most 12 of the points, as shares of the screen. */
    private static float[] shares(int[] path, Scene scene) {
        int n = path.length / 2, k = Math.min(12, n);
        float[] out = new float[2 * k];
        for (int i = 0; i < k; i++) {
            int j = k == 1 ? 0 : Math.round((float) i * (n - 1) / (k - 1));
            out[2 * i] = Math.max(0, Math.min(1, (float) path[2 * j] / scene.width));
            out[2 * i + 1] = Math.max(0, Math.min(1, (float) path[2 * j + 1] / scene.height));
        }
        return out;
    }

    /** Flicked away in the recent apps. */
    void close(String app, String called, long now) {
        while (newest() != null && (newest().what == Recording.Do.HOME || newest().maybe)) steps.remove(steps.size() - 1);
        Recording.Step s = new Recording.Step(Recording.Do.CLOSE);
        s.app = app;
        s.called = called;
        add(s, now);
        opened.remove(app);
        cur = "";
        chose = true;
    }

    // ------------------------------------------------------------------ typing, and the phone's own buttons

    /** What's in a text box now that somebody typed in it. */
    void typed(Spot box, String text, boolean secret, String called, long now) {
        if (box == null || !arrive(box.app, called, now)) return;
        if (secret) { yours(PASSWORD, now); return; }
        Recording.Step n = newest();
        if (n != null && n.what == Recording.Do.TYPE && same(n.spot, box)) {
            if (text.isEmpty()) steps.remove(steps.size() - 1); else n.text = text;
            last = now;
            return;
        }
        Recording.Step s = new Recording.Step(Recording.Do.TYPE);
        s.spot = box;
        s.text = text;
        s.maybe = home(box.app);
        add(s, now);
    }

    /** The enter, search or send key of the keyboard. sent: what was in the box is gone, so it went somewhere. */
    void enter(boolean sent, long now) {
        if (cur.isEmpty() || newest() != null && newest().what == Recording.Do.ENTER) return;
        Recording.Step s = new Recording.Step(Recording.Do.ENTER);
        if (sent) s.way = "send";
        add(s, now);
    }

    /** keys: the keyboard was open, and all this did was put it away. */
    void back(boolean keys, long now) {
        if (keys || cur.isEmpty() && !shade) return;
        if (shade) shade = false;
        Recording.Step n = newest();
        if (n != null && n.what == Recording.Do.BACK && n.text.isEmpty()) { n.n = Math.min(20, n.n + 1); last = now; return; }
        add(new Recording.Step(Recording.Do.BACK), now);
    }

    /** Back at an earlier page, however they got there. marks: what tells that page. far: so many pages at most. */
    void backTo(String marks, int far, long now) {
        if (marks.isEmpty()) { back(false, now); return; }
        Recording.Step n = newest();
        boolean more = n != null && n.what == Recording.Do.BACK;
        if (!more) add(n = new Recording.Step(Recording.Do.BACK), now);
        n.text = marks;
        n.n = Math.max(1, Math.min(6, far + (more ? n.n : 0)));
        last = now;
    }

    void shade(long now) { if (!shade) { add(new Recording.Step(Recording.Do.SHADE), now); shade = true; } }

    /** Asked Talkpoint for something, and it did it. */
    void said(String words, long now) {
        Recording.Step s = new Recording.Step(Recording.Do.SAY);
        s.text = words;
        add(s, now);
        chose = false;                                                      // where that led, it will lead again
        if (cur.isEmpty()) cur = "?";
    }

    // ------------------------------------------------------------------ taking back, and the end

    /** Forgets the newest step and says which it was, or null when there's none. */
    String undo() {
        if (steps.isEmpty()) return null;
        return Recording.say(steps.remove(steps.size() - 1));
    }

    Recording finish(String name, long clock) {
        Recording r = new Recording();
        r.name = name;
        r.made = clock;
        r.steps.addAll(steps);
        // Going home after closing an app changes nothing, and neither does looking for something on the home screen at the end.
        while (!r.steps.isEmpty() && r.steps.get(r.steps.size() - 1).maybe) r.steps.remove(r.steps.size() - 1);
        int n = r.steps.size();
        if (n > 1 && r.steps.get(n - 1).what == Recording.Do.HOME && r.steps.get(n - 2).what == Recording.Do.CLOSE) r.steps.remove(n - 1);
        if (r.steps.size() == 1 && (r.steps.get(0).what == Recording.Do.HOME || r.steps.get(0).what == Recording.Do.HAND)) r.steps.clear();
        return r;
    }
}
