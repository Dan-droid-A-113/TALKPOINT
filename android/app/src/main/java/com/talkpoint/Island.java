package com.talkpoint;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;

/**
 * The island on the screen: a small circle of glass under the status bar that opens into a big panel when something
 * is recognised, and shrinks back afterwards. With the dynamic island switched off it's the same glass, but it stays small:
 * the words are in a capsule that's no bigger than they are.
 *
 * What it shows is decided in IslandPlan, how that looks in IslandFace, and what's behind the glass is Frost's. This is its
 * window and its clock. At rest there is no window: Overlay, which is there anyway, draws the circle, and nothing runs.
 *
 * [feature: glass island]
 */
final class Island extends View {

    /** What it has to know about the rest of Talkpoint. */
    interface Host {
        /** What was asked for can still be stopped, so its words stay. */
        boolean underWay();
        /** The panel wouldn't cover anything that's needed. */
        boolean room();
        /** At one of the steps of a long task. */
        boolean task();
        /** Working something out, or carrying out a long task. */
        boolean busy();
        /** What's said now counts, without "Talkpoint" in front. */
        boolean attentive();
        /** Words are showing or not any more, and where. */
        void words(boolean on, Rect at);
        /** Something went wrong in here, so it has to go. The plain pill takes over. */
        void failed();
    }

    private static final int LOOK_AGAIN_MS = 400, LONG_MS = 12_000;

    private final TalkService s;
    private final WindowManager wm;
    private final WindowManager.LayoutParams lp;
    private final Overlay under;
    private final Host host;
    private final Frost frost;
    private final IslandPlan plan = new IslandPlan();
    private IslandFace face;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable again = this::refresh, hide = this::hideWindow, seen = this::firstFrameSeen;
    private final Rect area = new Rect(), told = new Rect(), whole = new Rect(), page = new Rect();
    private final int[] loc = new int[2];

    private Overlay.Ear ear = Overlay.Ear.OFF;
    private long earAt;
    private String shown = "";             // what it was asked to show last, so that nothing is drawn when that's still the same
    private boolean attentive, words, gone, dark;
    private boolean open;                  // this window is showing
    private boolean covers;                // it has reached the screen, so it's this window that draws and not the layer below
    private boolean ticking;
    private long lastTick;
    private int width, height, bar, camera;
    private boolean little;                // the dynamic island is off, so it never opens
    private float density, scale;
    private boolean night, edged;          // the phone's theme is dark; the glass is clear at its edge
    private boolean moves;                          // also when the phone's own animations are off, which battery saver does too
    private boolean tone;                  // dark glass with white words, or light glass with dark ones
    private final java.util.Map<String, Integer> pages = new java.util.HashMap<>();             // how bright each app is behind the panel, from the pictures of it so far
    private final Runnable suits = this::suits;

    /** Added after Overlay, so that it lies on top of the numbers. little: it never opens. soft: what's behind the words is softened. edged: the glass is clear at its edge. moves: also when the phone's animations are off. */
    Island(TalkService s, WindowManager wm, Overlay under, boolean little, boolean soft, boolean edged, boolean moves, Host host) {
        super(s);
        this.s = s;
        this.wm = wm;
        this.under = under;
        this.host = host;
        this.little = plan.small = little;
        this.edged = edged;
        this.moves = moves;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(GONE);
        frost = new Frost(s, wm, soft, this::frame);               // its window first, so that it's below this one
        lp = window("Talkpoint island");
        try { measure(); wm.addView(this, lp); } catch (RuntimeException e) { gone = true; main.removeCallbacksAndMessages(null); frost.remove(); throw e; }
    }

    /** A window that touches go straight through. */
    static WindowManager.LayoutParams window(String name) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        place(p, name);
        return p;
    }

    static void place(WindowManager.LayoutParams p, String name) {
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.setTitle(name);
        if (Build.VERSION.SDK_INT >= 28) p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        if (Build.VERSION.SDK_INT >= 30) p.setFitInsetsTypes(0);
        if (Build.VERSION.SDK_INT >= 34) p.setCanPlayMoveAnimation(false);
    }

    static final String PREF_CLEAR = "glass_see_through";
    static int clearness(Context c) { return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).getInt(PREF_CLEAR, IslandPlan.CLEAR); }

    int clearness() { return face != null ? face.clearness() : clearness(s); }

    /** How see-through the glass is, in percent. */
    void clearness(int c) { if (face != null) face.clearness(c); frost.pale = 1 - c / 100f; shown = ""; refresh(); frame(); }

    /** The screen was turned, or the theme or the text size changed. */
    void configure() { if (!gone) try { measure(); } catch (RuntimeException e) { failed(e); } }

    private void measure() {
        Configuration c = getResources().getConfiguration();
        Rect scr = s.screen();
        int top = statusBar(s, wm), hole = camera(scr.width());
        float d = getResources().getDisplayMetrics().density;
        boolean dark = (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (face != null && scr.width() == width && scr.height() == height && top == bar && hole == camera && d == density && c.fontScale == scale && dark == night) return;
        if (face == null || d != density || c.fontScale != scale) { face = new IslandFace(d, c.fontScale, Letters.of(s, 520), Letters.of(s, 520)); face.clearness(clearness(s)); frost.pale = 1 - clearness(s) / 100f; }
        width = scr.width();
        height = scr.height();
        bar = top;
        camera = hole;
        density = d;
        scale = c.fontScale;
        night = dark;
        tone = dark;
        face.theme(dark);
        face.edged(edged);
        frost.look(edged, dark);
        tone();
        face.little(little);
        face.place(width, height, top, camera);
        face.whole(whole);
        face.needs(page);
        frost.beside = face.beside();
        lp.width = width;
        lp.height = Math.round(face.bottom() + 24 * d);
        if (isAttachedToWindow()) try { wm.updateViewLayout(this, lp); } catch (RuntimeException e) { Log.i(TalkService.TAG, "island: " + e); }
        frost.place(whole, d);
        shown = "";
        refresh();
    }

    /** How far down a camera in the middle of the upper edge reaches, or 0 when there's none there. */
    private int camera(int wide) {
        if (Build.VERSION.SDK_INT < 30) return 0;
        try {
            android.view.DisplayCutout cut = wm.getCurrentWindowMetrics().getWindowInsets().getDisplayCutout();
            if (cut == null) return 0;
            Rect r = cut.getBoundingRectTop();
            if (r.isEmpty() || r.right < wide * 0.4f || r.left > wide * 0.6f) return 0;
            int low = r.bottom;
            if (r.width() < r.height()) low = Math.min(low, (r.top + r.bottom + r.width()) / 2);          // most phones only tell the whole strip it's in, and a round one is in the middle of that
            android.graphics.Path exact = Build.VERSION.SDK_INT >= 31 ? cut.getCutoutPath() : null;
            if (exact != null) {
                android.graphics.RectF b = new android.graphics.RectF();
                exact.computeBounds(b, true);
                if (!b.isEmpty() && b.bottom > 0 && b.right > wide * 0.4f && b.left < wide * 0.6f && b.width() < wide * 0.5f) low = Math.min(low, Math.round(b.bottom));
            }
            return low;
        } catch (RuntimeException e) { Log.i(TalkService.TAG, "island: " + e); return 0; }
    }

    /** The dynamic island was switched on or off: it opens from now on, or it stays small. */
    void little(boolean on) {
        if (on == little) return;
        little = plan.small = on;
        plan.away();
        width = 0;                                    // so that all of it is placed anew
        face.behind(null);
        frost.done();
        configure();
        frame();
        under.invalidate();
    }

    boolean little() { return little; }

    static int statusBar(TalkService s, WindowManager wm) {
        if (Build.VERSION.SDK_INT >= 30) try {
            return wm.getCurrentWindowMetrics().getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout()).top;
        } catch (RuntimeException e) { Log.i(TalkService.TAG, "island: " + e); }
        int id = s.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? s.getResources().getDimensionPixelSize(id) : Math.round(24 * s.getResources().getDisplayMetrics().density);
    }

    void remove() {
        gone = true;
        open = false;
        main.removeCallbacksAndMessages(null);
        frost.remove();
        try { wm.removeViewImmediate(this); } catch (RuntimeException ignored) {}
    }

    /** Its switches: what's behind the words is softened, the glass is clear at its edge, and it moves even when nothing else on the phone does. */
    void glass(boolean soft, boolean clearEdge, boolean moves) {
        this.moves = moves;
        frost.wanted(soft);
        if (clearEdge != edged) {
            edged = clearEdge;
            face.edged(edged);
            tone = !night;                            // so that both are told anew
            tone();
            frost.place(whole, density);
            face.behind(null);
            frost.done();                             // the next picture is made for the new look
        }
        refresh();
        frame();
        if (!open) under.invalidate();
    }

    /** Talkpoint is somebody's hands, so a mistake in how something looks must never stop it. */
    private void failed(RuntimeException e) {
        if (gone) return;
        gone = true;
        main.removeCallbacksAndMessages(null);
        Log.w(TalkService.TAG, "island: something went wrong, so the plain pill takes over", e);
        host.failed();
    }

    // ------------------------------------------------------------------ what happens

    private static long now() { return SystemClock.uptimeMillis(); }

    /** Windows may only be touched on the main thread. What's called from another one happens there in a moment. */
    private void here(Runnable r) { if (Looper.myLooper() == main.getLooper()) r.run(); else main.post(() -> { if (!gone) r.run(); }); }

    void hear(String said, boolean goesOn, boolean mine) { here(() -> { face.note(""); plan.hear(said, goesOn, mine, host.room(), now()); refresh(); }); }
    void say(String said) { here(() -> { plan.say(said, host.room(), host.task(), now()); refresh(); }); }
    void warn(String said) { here(() -> { plan.warn(said, now()); refresh(); }); }
    void turn() { here(() -> plan.turn(now())); }
    void typing(boolean on) { here(() -> { plan.typing(on); refresh(); }); }
    void recording(String s) { here(() -> { face.recording(!s.isEmpty()); plan.recording(s); refresh(); frame(); }); }       // [feature: record action]
    void ear(Overlay.Ear e) { here(() -> { if (e != ear) earAt = now(); ear = e; if (e != Overlay.Ear.LISTENING) level(0); refresh(); }); }
    void away() { here(() -> { face.lift(0); plan.away(); refresh(); frame(); host.words(words, area); }); }
    void lift(float dy) { face.lift(dy); frame(); }
    void finger(boolean down) { plan.finger(down, now()); refresh(); }
    void note(String small) { here(() -> { face.note(small); frame(); }); }

    /** The voice right now, 0 to 1. */
    void level(float v) {
        plan.voice(v, now());
        if (face.voice(v)) frame();
        IslandPlan.Mood m = mood();
        if (m == IslandPlan.Mood.LISTENING && face.mood() != m) refresh();
    }

    /** The screen went off or came on. While it's off nothing moves. */
    void dark(boolean off) { dark = off; if (off) { main.removeCallbacks(again); return; } shown = ""; configure(); refresh(); }

    /** For tests: how big it is, its mood, where it is, and whether Android blurs what's behind it. */
    String state() { return (little ? "small " : "") + plan.form + " " + mood() + " at=" + area.centerX() + "," + area.centerY() + " size=" + area.width() + "x" + area.height() + (open ? " window" : "") + (frost.live() ? " blur=" + Math.round(frost.much() * 100) + "%" : face.hasBehind() ? " picture" : " no blur"); }

    /** Another app came to the front. */
    void behindChanged() {
        if (open && plan.form != IslandPlan.Form.CIRCLE) main.postDelayed(() -> picture(true), 260);
        else if (!open) {
            if (!pages.isEmpty()) { main.removeCallbacks(suits); main.postDelayed(suits, 160); }
            // The same app can have white pages and dark ones, so once the new page stands still, it's looked at where the circle is.
            if (edged) { main.removeCallbacks(peek); main.postDelayed(peek, Math.max(420, peekedAt + 1500 - now())); }
        }
    }

    private long peekedAt = -10_000;
    private final Runnable peek = this::peek;

    private void peek() {
        if (open || gone || dark || !edged) return;
        peekedAt = now();
        final String app = s.front();
        frost.bright(at(), light -> {
            if (open || gone || !app.equals(s.front())) return;
            if (!app.isEmpty()) pages.put(app, light);
            if (TestRun.on()) Log.i(TalkService.TAG, "GLASS behind the circle: brightness " + light);
            suits();
        });
    }

    /** The circle at rest, on another app's page. */
    private void suits() {
        if (open || gone) return;
        boolean was = tone;
        tone();
        if (was != tone) under.invalidate();
    }

    /**
     * Dark glass with white words or light glass with dark ones, whichever can be clearer on this page. It doesn't change while the same
     * page is behind the words: an app that's seen for the first time gets the phone's own theme, and what suits it from the next time on.
     */
    private void tone() {
        Integer light = edged && !pages.isEmpty() ? pages.get(s.front()) : null;
        boolean dark = light == null ? night : FrostMath.night(light, night);
        if (dark == tone) return;
        tone = dark;
        face.theme(dark);
        frost.look(edged, dark);
    }

    /** Where it is, or will be in a moment. */
    Rect at() { Rect r = new Rect(); face.area(r); return r; }

    /** The panel when it's open. */
    Rect whole() { return whole; }

    boolean words() { return words; }

    /** The first line below the island that something else can begin on. */
    int below() { return face.below(); }

    private IslandPlan.Mood mood() { return pretended != null ? pretended : plan.mood(ear == Overlay.Ear.OFF, ear == Overlay.Ear.SLEEPING, attentive, now()); }

    private IslandPlan.Mood pretended;

    /** Only for tests, where the microphone is off: looks as if it were awake, listening, thinking or asleep. "" or null ends that. */
    void pretend(String mood, float voice) {
        pretended = null;
        if (mood != null && !mood.isEmpty()) try { pretended = IslandPlan.Mood.valueOf(mood.toUpperCase(java.util.Locale.ROOT)); } catch (IllegalArgumentException ignored) {}
        face.voice(pretended == null ? 0 : voice);
        refresh();
    }

    /** Something changed, or was due to: what's to be seen now, and when to look again. */
    private void refresh() {
        main.removeCallbacks(again);
        if (!gone) try { look(); } catch (RuntimeException e) { failed(e); }
    }

    private void look() {
        long now = now();
        attentive = host.attentive();
        boolean busy = ear == Overlay.Ear.WORKING || host.busy();
        boolean stuck = ear == Overlay.Ear.WORKING && now - earAt > LONG_MS && !host.busy();         // waiting for the microphone, for example: nothing to spin for
        face.hold(stuck);
        plan.thinking(busy, now);
        long next = plan.look(host.underWay(), host.room(), host.task(), now), quiet = plan.quietIn(now);
        if (quiet >= 0) next = next < 0 ? quiet : Math.min(next, quiet);
        if (attentive || busy && !stuck) next = next < 0 ? LOOK_AGAIN_MS : Math.min(next, LOOK_AGAIN_MS);
        if (next >= 0 && !dark) main.postDelayed(again, next + 10);
        IslandPlan.Mood mood = mood();
        String is = plan.form + " " + mood + " " + plan.live + plan.warning + stuck + " " + plan.heard + "\n" + plan.text;
        boolean changed = !is.equals(shown);
        shown = is;
        boolean opens = plan.form != IslandPlan.Form.CIRCLE && !open;
        if (opens) tone();
        face.show(plan, mood);
        if (opens) showWindow();
        boolean on = plan.words();
        face.area(area);
        if (on != words || on && !area.equals(told)) {
            words = on;
            told.set(area);
            host.words(on, area);
        }
        if (changed) { if (TestRun.on()) Log.i(TalkService.TAG, "ISLAND now " + plan.form + " " + mood); frame(); }
    }

    // ------------------------------------------------------------------ its window, only there while it's more than a circle

    private void showWindow() {
        open = true;
        covers = false;
        main.removeCallbacks(hide);
        main.removeCallbacks(seen);
        // Until this window has reached the screen, empty, the layer below goes on drawing. Then they swap within one frame, so that nothing blinks.
        if (Build.VERSION.SDK_INT >= 29) try { getViewTreeObserver().registerFrameCommitCallback(() -> main.post(seen)); } catch (RuntimeException ignored) {}
        main.postDelayed(seen, Build.VERSION.SDK_INT >= 29 ? 150 : 60);
        setVisibility(VISIBLE);
        invalidate();                                  // it may still have been there from a moment ago
    }

    private void firstFrameSeen() {
        main.removeCallbacks(seen);
        if (!open || covers) return;
        covers = true;
        invalidate();                                  // in this order, so that there's never a frame without it
        under.invalidate();
    }

    private void hideWindow() { if (!open) setVisibility(GONE); }

    /** One softened picture of the app, for phones that can't blur what's behind a window. another: it's another page than when the panel opened. */
    private void picture(boolean another) {
        if (gone || !open || plan.form == IslandPlan.Form.CIRCLE) return;
        frost.turns(another, night);
        final String app = edged ? s.front() : "";
        pictureAt = now();
        frost.picture(page, p -> {
            if (!app.isEmpty() && frost.light() >= 0 && p != null) pages.put(app, frost.light());
            if (!open) return;
            if (p == null) { if (!face.hasBehind()) face.blind(edged); frame(); return; }
            if (edged && p.night != tone) { tone = p.night; face.turn(tone); }
            face.behind(p);
            frame();
        });
    }

    private long pictureAt;                        // when the last picture was asked for
    private final Runnable moved = () -> picture(true);

    /** Something on the page behind has changed or moved. Through clear glass that's seen, so there's a new picture, at most two or three a second and only while it's open. "Typing" and "Recording" may be there for minutes, so for them it's one every few seconds. */
    void behindMoved() {
        if (!edged || !open || plan.form == IslandPlan.Form.CIRCLE || !face.hasBehind() || main.hasCallbacks(moved)) return;
        main.postDelayed(moved, Math.max(90, pictureAt + (plan.words() ? 420 : 2500) - now()));
    }

    // ------------------------------------------------------------------ its clock, which only runs while something moves

    private void frame() {
        if (ticking || gone || dark) return;
        ticking = true;
        Choreographer.getInstance().postFrameCallback(tick);
    }

    private final Choreographer.FrameCallback tick = nanos -> {
        ticking = false;
        if (!gone) try { step(nanos); } catch (RuntimeException e) { failed(e); }
    };

    private void step(long nanos) {
        long at = nanos / 1_000_000;
        float dt = lastTick == 0 ? 0 : Math.min(0.05f, Math.max(0, at - lastTick) / 1000f);
        lastTick = at;
        boolean animated = moves || ValueAnimator.areAnimatorsEnabled(), panel = plan.form == IslandPlan.Form.PANEL;
        boolean moving = face.step(at, animated);
        // The blur has the shape of the open panel, so it only comes in once the glass has nearly got there.
        if ((panel || (edged || little) && plan.form == IslandPlan.Form.STRIP) && open && !face.hasBehind()) { if (frost.ready()) picture(false); else if (edged && frost.blind()) face.blind(true); }
        moving |= frost.step(dt, open && panel, face.grown() > 0.93f, animated);
        face.clear(frost.live() ? Math.max(0.5f, frost.much()) : 0);
        if (open && face.circle() && !frost.showing()) {
            open = false;                              // back to the layer below, and this window goes a moment later
            face.behind(null);
            face.blind(false);
            main.removeCallbacks(moved);
            frost.done();
            tone();
            under.invalidate();
            invalidate();
            main.postDelayed(hide, 50);
        } else if (open && covers) invalidate(); else under.invalidate();
        if (moving) frame(); else { lastTick = 0; face.pause(); }
    }

    @Override protected void onDraw(Canvas c) {
        if (!open || !covers) return;
        getLocationOnScreen(loc);
        c.translate(-loc[0], -loc[1]);
        paint(c);
    }

    /** Called by the layer below, which draws the circle at rest. In screen coordinates. */
    void rest(Canvas c) { if (!open || !covers) paint(c); }

    private void paint(Canvas c) {
        if (gone) return;
        int was = c.save();
        try { face.draw(c); } catch (RuntimeException e) { failed(e); }
        c.restoreToCount(was);
    }

    /** The circle in one of its states, for the explanation in Controls. */
    static final class Key extends View {
        private static final int SIZE = 36;
        private final IslandFace face;
        private final int px;

        Key(Context c, IslandPlan.Mood mood) {
            super(c);
            float d = getResources().getDisplayMetrics().density;
            px = Math.round(SIZE * d);
            face = new IslandFace(d, 1, Letters.of(c, 520), Letters.of(c, 520));
            face.theme((getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
            face.edged(Features.on(c, Features.CLEAR));
            face.place(px, px * 20, 0);
            face.voice(mood == IslandPlan.Mood.LISTENING ? 0.6f : 0);
            face.show(new IslandPlan(), mood);
            face.step(1, false);
        }

        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(px, px); }
        @Override protected void onDraw(Canvas c) { face.draw(c); }
    }
}
