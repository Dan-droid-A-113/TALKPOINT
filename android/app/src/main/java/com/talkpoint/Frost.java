package com.talkpoint;

import android.accessibilityservice.AccessibilityService;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * What's behind the glass: a picture of the app, nearly sharp for the edge of clear glass and softened behind the words, or all of it blurred for frosted glass.
 *
 * Android 12 and later can do that by itself, live, for a window. That window is here: it lies under the island, has the shape
 * of the open panel and holds nothing. Phones that can't (or have it switched off) get one picture of the app instead, softened
 * until nothing in it can be read. It stays in memory, goes nowhere, and is thrown away when the panel closes. In battery
 * saver Android blurs nothing, so it's the one picture then as well. In apps that forbid pictures the glass is just denser.
 *
 * [feature: glass island]
 */
final class Frost {

    private static final float BLUR = 26, ROUND = 34, CELL = 4.7f;             // dp
    private static final int TOO_SOON = 3;                                     // Android allows about three pictures a second

    private final TalkService s;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "talkpoint-frost"); t.setDaemon(true); return t; });

    private boolean on;                     // its switch
    private volatile boolean edged = true, night = true;     // the glass is clear at its edge; the words on it are white
    private volatile boolean turns, phone = true;            // the words may change with the page; the phone's theme is dark
    volatile float pale = 0.5f;                              // how much of the haze lies over the page, 0 to 1
    volatile int beside;                                     // the small capsule: so many rows of the picture above and below it are only beside it
    private boolean can;                    // Android blurs what's behind a window, right now
    private Consumer<Boolean> told;
    private Dialog pane;
    private boolean paneShown;
    private final Rect at = new Rect();
    private float dp = 1, much;             // how much of the blur there is, 0 to 1
    private int radius, round;
    private boolean asked;                  // a picture was taken, or tried, for this panel

    /** changed: called when Android starts or stops blurring, for example because of battery saver. */
    Frost(TalkService s, WindowManager wm, boolean on, Runnable changed) {
        this.s = s;
        this.wm = wm;
        this.on = on;
        if (Build.VERSION.SDK_INT < 31) return;
        try {
            build();
            told = yes -> { can = yes; Log.i(TalkService.TAG, "glass: this phone " + (yes ? "blurs by itself" : "doesn't blur by itself now")); changed.run(); };
            wm.addCrossWindowBlurEnabledListener(told);
            can = wm.isCrossWindowBlurEnabled();
        } catch (RuntimeException e) { Log.w(TalkService.TAG, "glass: " + e); can = false; }
    }

    private void build() {
        Dialog d = new Dialog(s, android.R.style.Theme_Translucent_NoTitleBar);
        Window w = d.getWindow();
        w.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
        w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setWindowAnimations(0);
        WindowManager.LayoutParams p = w.getAttributes();
        Island.place(p, "Talkpoint glass");
        w.setAttributes(p);
        d.setCancelable(false);
        d.setContentView(new View(s));
        d.show();
        d.hide();
        pane = d;
    }

    /** Where the open panel is. */
    void place(Rect whole, float density) {
        at.set(whole);
        dp = density;
        if (pane == null) return;
        Window w = pane.getWindow();
        GradientDrawable shape = new GradientDrawable();          // Android takes the round corners of the blur from this
        shape.setColor(0x03808080);
        int in = edged ? Math.round(IslandFace.RIM * dp) : 0;
        shape.setCornerRadius(ROUND * dp - in);
        w.setBackgroundDrawable(shape);
        WindowManager.LayoutParams p = w.getAttributes();
        p.x = whole.left + in;
        p.y = whole.top + in;
        p.width = whole.width() - 2 * in;
        p.height = whole.height() - 2 * in;
        w.setAttributes(p);
    }

    void wanted(boolean yes) { on = yes; }

    private volatile int light = -1;

    /** How bright the page in the last picture was behind the panel, 0 to 255, or -1. */
    int light() { return light; }

    /** edged: clear at its edge, so what's behind is only softened further in, and is as dark or as light as the words need it. night: they're white. */
    void look(boolean edged, boolean night) { this.edged = edged; this.night = night; }

    /** Whether the next picture may say what colour the words get, for example because another app has come to the front. phone: its theme is dark. */
    void turns(boolean yes, boolean phone) { turns = yes; this.phone = phone; }

    /** The last picture was made for white words. */
    boolean night() { return night; }

    /** There's a real blur, or there will be. Clear glass isn't blurred: it bends the page at its edge, and for that it needs a picture of it. */
    boolean live() { return on && can && pane != null && !edged; }

    /** Nothing will ever be seen through it: Android is too old for a picture, or the switch is off. */
    boolean blind() { return !live() && (!on || Build.VERSION.SDK_INT < 34); }

    /** What's behind the glass: nearly sharp (null for frosted glass), softened, and where on the screen that is. night: white words can be read on it, and dark ones otherwise. */
    static final class Page {
        final Bitmap near, soft;
        final Rect at;
        final boolean night;
        Page(Bitmap near, Bitmap soft, Rect at, boolean night) { this.near = near; this.soft = soft; this.at = at; this.night = night; }
    }

    float much() { return much; }

    boolean showing() { return much > 0; }

    /** Brings the blur in, or takes it away. panel: it's open or opening, so its window can get ready. True while the blur is on its way. */
    boolean step(float dt, boolean panel, boolean wanted, boolean animated) {
        boolean yes = panel && wanted && live();
        if (panel && live() && !paneShown) { paneShown = true; pane.show(); }
        float to = yes ? 1 : 0;
        if (much != to) much = !animated ? to : yes ? Math.min(1, much + dt / 0.14f) : Math.max(0, much - dt / 0.06f);
        int r = Math.round(BLUR * dp * much * (2 - much));
        if (r != radius && pane != null && Build.VERSION.SDK_INT >= 31) { radius = r; pane.getWindow().setBackgroundBlurRadius(r); }
        if (!panel && much == 0 && paneShown) { paneShown = false; pane.hide(); }
        return much != to;
    }

    /** Whether a picture has to be taken for this panel. */
    boolean ready() { return on && !live() && !asked && Build.VERSION.SDK_INT >= 34; }

    /** The panel is closed. */
    void done() { asked = false; round++; }

    /** A picture of the app in front, without Talkpoint's own windows. then gets null when there's none to be had, for example in an app that forbids it. */
    void picture(Rect want, Consumer<Page> then) {
        if (!on || live() || Build.VERSION.SDK_INT < 34) return;
        asked = true;
        final int mine = ++round;
        WORK.execute(() -> { try { take(new Rect(want), mine, 2, then); } catch (RuntimeException e) { Log.i(TalkService.TAG, "glass: no picture, " + e); tell(mine, null, then); } });
    }

    private void tell(int mine, Page p, Consumer<Page> then) { main.post(() -> { if (mine == round) then.accept(p); }); }

    private void take(Rect want, int mine, int tries, Consumer<Page> then) {
        if (Build.VERSION.SDK_INT < 34 || mine != round) return;
        AccessibilityWindowInfo w = under(want);
        if (w == null) { tell(mine, null, then); return; }
        final long began = SystemClock.elapsedRealtimeNanos();
        final Rect app = new Rect();
        w.getBoundsInScreen(app);
        s.takeScreenshotOfWindow(w.getId(), WORK, new AccessibilityService.TakeScreenshotCallback() {
            @Override public void onSuccess(AccessibilityService.ScreenshotResult r) {
                final long got = SystemClock.elapsedRealtimeNanos();
                final Rect part = new Rect(want);
                Page p = null;
                try (android.hardware.HardwareBuffer b = r.getHardwareBuffer()) {
                    if (mine != round) return;
                    p = soften(Bitmap.wrapHardwareBuffer(b, r.getColorSpace()), app, part);
                } catch (RuntimeException e) { Log.i(TalkService.TAG, "glass: " + e); }
                if (TestRun.on()) Log.i(TalkService.TAG, "GLASS picture after " + (got - began) / 1_000_000 + " ms, made in " + (SystemClock.elapsedRealtimeNanos() - got) / 1_000_000 + " ms" + (p == null ? ", nothing" : ", brightness " + light + (p.night ? ", white words" : ", dark words")));
                tell(mine, p, then);
            }
            @Override public void onFailure(int code) {
                if (code == TOO_SOON && tries > 0) main.postDelayed(() -> WORK.execute(() -> take(want, mine, tries - 1, then)), 350);
                else { if (TestRun.on()) Log.i(TalkService.TAG, "GLASS no picture, " + code); tell(mine, null, then); }
            }
        });
    }

    /** How bright the page is there, 0 to 255, for the small circle: its sign has to be seen on it. One small look, nothing of it is kept. then isn't called when there's no picture to be had. */
    void bright(Rect where, java.util.function.IntConsumer then) {
        if (!on || Build.VERSION.SDK_INT < 34) return;
        final Rect want = new Rect(where);
        WORK.execute(() -> {
            try {
                AccessibilityWindowInfo w = under(want);
                if (w == null) return;
                final Rect app = new Rect();
                w.getBoundsInScreen(app);
                if (!want.intersect(app)) return;
                s.takeScreenshotOfWindow(w.getId(), WORK, new AccessibilityService.TakeScreenshotCallback() {
                    @Override public void onSuccess(AccessibilityService.ScreenshotResult r) {
                        try (android.hardware.HardwareBuffer b = r.getHardwareBuffer()) {
                            Bitmap hard = Bitmap.wrapHardwareBuffer(b, r.getColorSpace());
                            if (hard == null) return;
                            int x = want.left - app.left, y = want.top - app.top, w = Math.min(want.width(), hard.getWidth() - x), h = Math.min(want.height(), hard.getHeight() - y);
                            if (w < 8 || h < 8) return;
                            Bitmap all = hard.copy(Bitmap.Config.ARGB_8888, false);
                            hard.recycle();
                            if (all == null) return;
                            int[] px = new int[w * h];
                            all.getPixels(px, 0, w, x, y, w, h);                 // only the small piece behind the circle
                            all.recycle();
                            if (FrostMath.holes(px)) FrostMath.fill(px, wallpaper());
                            final int l = FrostMath.light(px);
                            main.post(() -> then.accept(l));
                        } catch (RuntimeException e) { Log.i(TalkService.TAG, "glass: " + e); }
                    }
                    @Override public void onFailure(int code) {}
                });
            } catch (RuntimeException e) { Log.i(TalkService.TAG, "glass: " + e); }
        });
    }

    /** The part of the app that lies behind the panel. part becomes where that is on the screen. */
    private Page soften(Bitmap hard, Rect app, Rect part) {
        if (hard == null || !part.intersect(app)) return null;
        int x = part.left - app.left, y = part.top - app.top, w = Math.min(part.width(), hard.getWidth() - x), h = Math.min(part.height(), hard.getHeight() - y);
        if (w < 40 || h < 40) return null;
        Bitmap all = hard.copy(Bitmap.Config.ARGB_8888, false);
        hard.recycle();
        if (all == null) return null;
        int[] px = new int[w * h];
        all.getPixels(px, 0, w, x, y, w, h);
        all.recycle();
        boolean clear = edged;
        int nw = (w + 1) / 2, nh = (h + 1) / 2;
        int[] there = null;                                    // the home screen: the wallpaper isn't in the picture, and through the glass it's seen as it is
        if (FrostMath.holes(px)) { there = FrostMath.there(px, w, h, nw, nh); FrostMath.fill(px, wallpaper()); }
        int cols = Math.max(2, Math.round(w / (CELL * dp))), rows = Math.max(2, Math.round(h / (CELL * dp)));
        if (!clear) { int[] soft = FrostMath.soften(px, w, h, cols, rows); light = FrostMath.light(soft); return new Page(null, Bitmap.createBitmap(soft, cols, rows, Bitmap.Config.ARGB_8888), part, night); }
        light = FrostMath.light(FrostMath.small(px, w, h, cols, rows));
        boolean white = night;
        int[] haze = null;
        if (turns) {
            int[] forDark = haze(px, w, h, cols, rows, false), forWhite = haze(px, w, h, cols, rows, true);
            int in = beside, more = in / 3;
            white = in == 0 || h < 3 * in ? FrostMath.white(px, w, h, forDark, forWhite, cols, rows, pale, FrostMath.night(light, phone))
                    : FrostMath.white(px, w, h, w / 5, in + more, w * 4 / 5, h - in - more, forDark, forWhite, cols, rows, pale, 4.5f, FrostMath.night(light, phone));
            light = white ? Math.min(light, 90) : Math.max(light, 140);          // so that this app begins with the right colour next time
            haze = white ? forWhite : forDark;
            night = white;
        }
        if (haze == null) haze = haze(px, w, h, cols, rows, white);
        int[] near = FrostMath.near(px, w, h, nw, nh);
        if (there != null) for (int i = 0; i < near.length; i++) near[i] = near[i] & 0xFFFFFF | there[i] << 24;
        return new Page(Bitmap.createBitmap(near, nw, nh, Bitmap.Config.ARGB_8888), Bitmap.createBitmap(haze, cols, rows, Bitmap.Config.ARGB_8888), part, white);
    }

    /** The app that's behind the glass. Usually that's the one in front, but when only a small window is in front, such as a question, it's the one below that. */
    private AccessibilityWindowInfo under(Rect glass) {
        AccessibilityWindowInfo front = s.frontWindow();
        Rect b = new Rect();
        if (front != null) { front.getBoundsInScreen(b); if (b.contains(glass.centerX(), glass.centerY())) return front; }
        for (AccessibilityWindowInfo w : s.getWindows()) {                             // from the top down
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            w.getBoundsInScreen(b);
            if (b.contains(glass.centerX(), glass.centerY())) return w;
        }
        return front;
    }

    private int wall;                                        // only used by WORK
    private long wallAt;

    /** The colour the wallpaper has most of. Android tells that to everybody, unlike the wallpaper itself. */
    private int wallpaper() {
        long now = SystemClock.elapsedRealtime();
        if (wall != 0 && now - wallAt < 30_000) return wall;
        int is = phone ? 0xFF26282E : 0xFFDADCE2;
        try {
            android.app.WallpaperColors c = Build.VERSION.SDK_INT < 27 ? null : android.app.WallpaperManager.getInstance(s).getWallpaperColors(android.app.WallpaperManager.FLAG_SYSTEM);
            if (c != null) {
                is = c.getPrimaryColor().toArgb() | 0xFF000000;
                // A bright wallpaper can have a dark main colour, and the other way round. Android knows which letters can be read on it.
                boolean bright = Build.VERSION.SDK_INT >= 31 ? (c.getColorHints() & android.app.WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0 : FrostMath.light(new int[] {is}) >= 128;
                for (android.graphics.Color other : new android.graphics.Color[] {c.getSecondaryColor(), c.getTertiaryColor()}) {
                    if (other == null || FrostMath.light(new int[] {is}) >= 128 == bright) continue;
                    is = other.toArgb() | 0xFF000000;
                }
            }
        } catch (RuntimeException e) { Log.i(TalkService.TAG, "glass: " + e); }
        wall = is;
        wallAt = now;
        return is;
    }

    private static int[] haze(int[] px, int w, int h, int cols, int rows, boolean white) { return FrostMath.haze(FrostMath.readable(FrostMath.ground(px, w, h, cols, rows, white), white), cols, rows); }

    void remove() {
        round++;
        main.removeCallbacksAndMessages(null);
        if (Build.VERSION.SDK_INT >= 31 && told != null) try { wm.removeCrossWindowBlurEnabledListener(told); } catch (RuntimeException ignored) {}
        told = null;
        if (pane != null) try { pane.dismiss(); } catch (RuntimeException ignored) {}
        pane = null;
    }
}
