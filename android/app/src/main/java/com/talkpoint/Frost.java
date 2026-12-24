package com.talkpoint;

import android.accessibilityservice.AccessibilityService;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * What makes the glass frosted: the app behind the panel, blurred.
 *
 * Android 12 and later can do that by itself, live, for a window. That window is here: it lies under the island, has the shape
 * of the open panel and holds nothing. Phones that can't (or have it switched off) get one picture of the app instead, softened
 * until nothing in it can be read. It stays in memory, goes nowhere, and is thrown away when the panel closes. In battery
 * saver, and in apps that forbid pictures, the glass is just denser.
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
        shape.setCornerRadius(ROUND * dp);
        w.setBackgroundDrawable(shape);
        WindowManager.LayoutParams p = w.getAttributes();
        p.x = whole.left;
        p.y = whole.top;
        p.width = whole.width();
        p.height = whole.height();
        w.setAttributes(p);
    }

    void wanted(boolean yes) { on = yes; }

    /** There's a real blur, or there will be. */
    boolean live() { return on && can && pane != null; }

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

    /** A softened picture of the app in front, without Talkpoint's own windows. */
    void picture(Rect want, BiConsumer<Bitmap, Rect> then) {
        if (!on || live() || Build.VERSION.SDK_INT < 34) return;
        asked = true;
        if (s.getSystemService(PowerManager.class).isPowerSaveMode()) return;
        final int mine = ++round;
        WORK.execute(() -> { try { take(new Rect(want), mine, 2, then); } catch (RuntimeException e) { Log.i(TalkService.TAG, "glass: no picture, " + e); } });
    }

    private void take(Rect want, int mine, int tries, BiConsumer<Bitmap, Rect> then) {
        if (Build.VERSION.SDK_INT < 34 || mine != round) return;
        AccessibilityWindowInfo w = s.frontWindow();
        if (w == null) return;
        final Rect app = new Rect();
        w.getBoundsInScreen(app);
        s.takeScreenshotOfWindow(w.getId(), WORK, new AccessibilityService.TakeScreenshotCallback() {
            @Override public void onSuccess(AccessibilityService.ScreenshotResult r) {
                final Rect part = new Rect(want);
                Bitmap soft = null;
                try (android.hardware.HardwareBuffer b = r.getHardwareBuffer()) {
                    if (mine == round) soft = soften(Bitmap.wrapHardwareBuffer(b, r.getColorSpace()), app, part);
                } catch (RuntimeException e) { Log.i(TalkService.TAG, "glass: " + e); }
                final Bitmap done = soft;
                if (done != null) main.post(() -> { if (mine == round) then.accept(done, part); });
            }
            @Override public void onFailure(int code) {
                if (code == TOO_SOON && tries > 0) main.postDelayed(() -> WORK.execute(() -> take(want, mine, tries - 1, then)), 350);
            }
        });
    }

    /** The part of the app that lies behind the panel, as a tiny soft picture. part becomes where that is on the screen. */
    private Bitmap soften(Bitmap hard, Rect app, Rect part) {
        if (hard == null || !part.intersect(app)) return null;
        int x = part.left - app.left, y = part.top - app.top, w = Math.min(part.width(), hard.getWidth() - x), h = Math.min(part.height(), hard.getHeight() - y);
        if (w < 40 || h < 40) return null;
        Bitmap all = hard.copy(Bitmap.Config.ARGB_8888, false);
        hard.recycle();
        if (all == null) return null;
        int[] px = new int[w * h];
        all.getPixels(px, 0, w, x, y, w, h);
        all.recycle();
        int cols = Math.max(2, Math.round(w / (CELL * dp))), rows = Math.max(2, Math.round(h / (CELL * dp)));
        return Bitmap.createBitmap(FrostMath.soften(px, w, h, cols, rows), cols, rows, Bitmap.Config.ARGB_8888);
    }

    void remove() {
        round++;
        main.removeCallbacksAndMessages(null);
        if (Build.VERSION.SDK_INT >= 31 && told != null) try { wm.removeCrossWindowBlurEnabledListener(told); } catch (RuntimeException ignored) {}
        told = null;
        if (pane != null) try { pane.dismiss(); } catch (RuntimeException ignored) {}
        pane = null;
    }
}
