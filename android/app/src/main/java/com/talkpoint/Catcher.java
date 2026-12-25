package com.talkpoint;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.KeyCharacterMap;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

/**
 * A see-through window over the apps while something is being recorded, with a thin red frame. Many apps don't tell Android
 * what was tapped in them, so this window gets every touch first and then passes it on to the app just as it was. Android only
 * lets that begin once the finger has left the screen, so the page follows a moment after the finger.
 *
 * The status bar, the phone's own buttons and the keyboard stay free of it. [feature: record action]
 */
final class Catcher extends View {

    interface Host {
        /** A finger came down, so this is the moment to look at what's there. */
        void down(int x, int y);
        /** False when that has been dealt with, so it isn't passed on. */
        boolean tap(int x, int y, int ms, boolean hold);
        /** The same for a finger that moved. path: x and y of each point in a row. */
        boolean drag(int[] path, int ms);
        /** The phone took it for a gesture of its own: back, home or the recent apps. */
        void taken(int x, int y);
        /** A touch somewhere else: the keyboard, the status bar. missed: it was meant for the app, while this window was out of the way. */
        void elsewhere(boolean missed);
        /** What was touched has reached the app, or it hasn't, because another finger came in between. */
        void passed(boolean whole);
    }

    static final int HOLD_MS = 450;
    private static final int TAP_MS = 45, STEP_ASIDE_MS = 45, SLOWEST_MS = 420, BACK_MS = 150;

    private final TalkService s;
    private final WindowManager wm;
    private final WindowManager.LayoutParams lp;
    private final Host host;
    private final float dp;
    private final int slop;
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private boolean gone, moved, echoed, own;              // own: what's touching right now is Talkpoint itself
    private int turn;                                      // goes up with every touch that's passed on
    private long downAt, cameBack;                         // cameBack: since then this window takes touches again, though Android needs a moment for that
    private int x0, y0;
    /** One finger: where it went, and when it came and left. */
    private static final class Finger { final List<int[]> way = new ArrayList<>(); long from, to; }
    private final SparseArray<Finger> fingers = new SparseArray<>();
    private int most;                                      // so many were there at once
    private final Runnable held = () -> performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);

    Catcher(TalkService s, WindowManager wm, Rect where, Host host) {
        super(s);
        this.s = s;
        this.wm = wm;
        this.host = host;
        dp = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(s).getScaledTouchSlop();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(2 * dp);
        frame.setColor(0xB3FF3B30);
        lp = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT);
        Island.place(lp, "Talkpoint recording");
        set(where);
        wm.addView(this, lp);
    }

    private void set(Rect r) { lp.x = r.left; lp.y = r.top; lp.width = r.width(); lp.height = r.height(); }

    /** The keyboard came or went, or the screen was turned. */
    void place(Rect r) {
        if (gone || lp.x == r.left && lp.y == r.top && lp.width == r.width() && lp.height == r.height()) return;
        set(r);
        update();
    }

    private void update() { try { wm.updateViewLayout(this, lp); } catch (RuntimeException e) { Log.i(TalkService.TAG, "catcher: " + e); } }

    void remove() {
        gone = true;
        turn++;
        now = null;
        line.clear();
        removeCallbacks(held);
        try { wm.removeViewImmediate(this); } catch (RuntimeException ignored) {}
    }

    @Override protected void onDraw(Canvas c) {
        float in = 1.5f * dp, r = 10 * dp;
        box.set(in, in, getWidth() - in, getHeight() - in);
        c.drawRoundRect(box, r, r, frame);
    }

    // ------------------------------------------------------------------ touches

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        boolean away = aside() || SystemClock.uptimeMillis() - cameBack < BACK_MS;
        // Made by Talkpoint, on its way to the app: this window wasn't out of the way yet. A computer that taps for the person looks the same, but not at that moment.
        boolean made = e.getDeviceId() == KeyCharacterMap.VIRTUAL_KEYBOARD;
        if (a == MotionEvent.ACTION_OUTSIDE) { if (!made || !away) host.elsewhere(away); return false; }
        if (a == MotionEvent.ACTION_DOWN) own = made && away;
        if (own) { if (a == MotionEvent.ACTION_DOWN) echoed = true; return true; }
        float ox = e.getRawX() - e.getX(), oy = e.getRawY() - e.getY();
        switch (a) {
            case MotionEvent.ACTION_DOWN:
                fingers.clear();
                most = 1;
                moved = false;
                downAt = e.getEventTime();
                x0 = Math.round(e.getRawX());
                y0 = Math.round(e.getRawY());
                add(e, 0, ox, oy);
                removeCallbacks(held);
                postDelayed(held, HOLD_MS);
                host.down(x0, y0);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(held);
                add(e, e.getActionIndex(), ox, oy);
                most = Math.max(most, e.getPointerCount());
                return true;
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    Finger f = fingers.get(e.getPointerId(i));
                    if (f == null) continue;
                    for (int h = 0; h < e.getHistorySize(); h++) way(f, e.getHistoricalX(i, h) + ox, e.getHistoricalY(i, h) + oy);
                    way(f, e.getX(i) + ox, e.getY(i) + oy);
                    f.to = e.getEventTime();
                }
                if (!moved && Math.hypot(e.getRawX() - x0, e.getRawY() - y0) > slop) { moved = true; removeCallbacks(held); }
                return true;
            case MotionEvent.ACTION_POINTER_UP: up(e, e.getActionIndex()); return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(held);
                // On a busy phone the first thing heard of a movement can be its end.
                if (!moved && Math.hypot(e.getRawX() - x0, e.getRawY() - y0) > slop) { Finger f = fingers.get(e.getPointerId(0)); if (f != null) way(f, e.getX() + ox, e.getY() + oy); moved = true; }
                up(e, 0);
                finished((int) (e.getEventTime() - downAt));
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(held);
                fingers.clear();
                if (now != null) host.elsewhere(true); else host.taken(x0, y0);          // the touch before this one was only just getting to the app
                return true;
            default: return true;
        }
    }

    private void add(MotionEvent e, int i, float ox, float oy) {
        Finger f = new Finger();
        f.from = f.to = e.getEventTime();
        fingers.put(e.getPointerId(i), f);
        way(f, e.getX(i) + ox, e.getY(i) + oy);
    }

    private void up(MotionEvent e, int i) { Finger f = fingers.get(e.getPointerId(i)); if (f != null) f.to = e.getEventTime(); }

    private static void way(Finger f, float x, float y) {
        int[] p = {Math.max(0, Math.round(x)), Math.max(0, Math.round(y))};
        if (f.way.isEmpty() || Math.abs(f.way.get(f.way.size() - 1)[0] - p[0]) + Math.abs(f.way.get(f.way.size() - 1)[1] - p[1]) >= 2) f.way.add(p);
    }

    private void finished(int ms) {
        if (most > 1) { several(); return; }
        Finger f = fingers.size() == 0 ? null : fingers.valueAt(0);
        if (f == null) return;
        if (!moved) {
            boolean hold = ms >= HOLD_MS;
            if (host.tap(x0, y0, ms, hold)) pass(one(line(java.util.Collections.singletonList(new int[] {x0, y0})), hold ? Math.max(650, ms) : TAP_MS, false), null, hold ? Math.max(650, ms) : TAP_MS);
            return;
        }
        int[] path = new int[2 * f.way.size()];
        for (int i = 0; i < f.way.size(); i++) { path[2 * i] = f.way.get(i)[0]; path[2 * i + 1] = f.way.get(i)[1]; }
        if (!host.drag(path, ms)) return;
        // Slow at the end means no swing afterwards, so the finger rests there for a moment.
        int len = Math.max(60, Math.min(SLOWEST_MS, ms)), n = f.way.size();
        int[] last = f.way.get(n - 1), before = f.way.get(Math.max(0, n - 6));
        boolean rests = ms > 350 && Math.hypot(last[0] - before[0], last[1] - before[1]) < 6 * slop / 4f;
        GestureDescription.StrokeDescription go = one(line(f.way), len, rests);
        GestureDescription.StrokeDescription rest = !rests ? null : go.continueStroke(line(java.util.Collections.singletonList(last)), 0, 130, false);
        pass(go, rest, len + (rests ? 130 : 0));
    }

    private static Path line(List<int[]> way) {
        Path p = new Path();
        p.moveTo(way.get(0)[0], way.get(0)[1]);
        for (int i = 1; i < way.size(); i++) p.lineTo(way.get(i)[0], way.get(i)[1]);
        return p;
    }

    private static GestureDescription.StrokeDescription one(Path p, int ms, boolean goesOn) { return new GestureDescription.StrokeDescription(p, 0, ms, goesOn); }

    /** Two fingers, to make a map bigger for example. The app gets it, but it isn't a step. */
    private void several() {
        GestureDescription.Builder g = new GestureDescription.Builder();
        long all = 1;
        for (int i = 0; i < Math.min(fingers.size(), GestureDescription.getMaxStrokeCount()); i++) {
            Finger f = fingers.valueAt(i);
            long from = Math.max(0, f.from - downAt), len = Math.max(20, f.to - f.from);
            g.addStroke(new GestureDescription.StrokeDescription(line(f.way), from, len));
            all = Math.max(all, from + len);
        }
        pass(g.build(), null, all);
    }

    // ------------------------------------------------------------------ passing them on

    private boolean aside() { return (lp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0; }

    private void aside(boolean on) {
        if (gone || on == aside()) return;
        if (on) lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; else { lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; cameBack = SystemClock.uptimeMillis(); }
        update();
    }

    /** What a finger did, on its way to the app. rest: what comes right after it, because Android wants that in two parts. */
    private static final class Pass { GestureDescription go, rest; long ms; }
    private final java.util.ArrayDeque<Pass> line = new java.util.ArrayDeque<>();
    private Pass now;

    private static GestureDescription of(GestureDescription.StrokeDescription s) { return s == null ? null : new GestureDescription.Builder().addStroke(s).build(); }

    private void pass(GestureDescription.StrokeDescription go, GestureDescription.StrokeDescription rest, long ms) { pass(of(go), of(rest), ms); }

    /** One after the other, because a second touch can come before the first one has got to the app. */
    private void pass(GestureDescription go, GestureDescription rest, long ms) {
        Pass p = new Pass();
        p.go = go;
        p.rest = rest;
        p.ms = ms;
        line.add(p);
        if (now == null) next();
    }

    private void next() {
        now = line.poll();
        if (now != null) start(now, STEP_ASIDE_MS, 0);
    }

    private void start(Pass p, long wait, int again) {
        final int mine = ++turn;
        echoed = false;
        aside(true);
        postDelayed(() -> {
            if (mine != turn) return;
            send(p.go, done -> {
                if (mine != turn) return;
                if (echoed && again < 3) { start(p, wait + 60, again + 1); return; }
                if (!done || p.rest == null) { passed(done); return; }
                send(p.rest, d -> { if (mine == turn) passed(true); });
            });
        }, wait);
        postDelayed(() -> { if (mine == turn && now == p) { Log.i(TalkService.TAG, "catcher: no answer, back anyway"); passed(true); } }, wait + p.ms + 2000);
    }

    private void passed(boolean whole) {
        turn++;
        now = null;
        host.passed(whole);
        next();
        if (now == null) aside(false);
    }

    private void send(GestureDescription g, java.util.function.Consumer<Boolean> then) {
        boolean sent = false;
        try {
            sent = s.dispatchGesture(g, new AccessibilityService.GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) { then.accept(true); }
                @Override public void onCancelled(GestureDescription d) { then.accept(false); }
            }, null);
        } catch (RuntimeException e) { Log.i(TalkService.TAG, "catcher: " + e); }
        if (!sent) then.accept(false);
    }

    /** One of Talkpoint's own gestures is on its way to the app: out of the way for that long. */
    void letThrough(long ms) {
        final int mine = ++turn;
        aside(true);
        postDelayed(() -> { if (mine != turn) return; now = null; next(); if (now == null) aside(false); }, ms);
    }

    /** The free part of the screen: without the status bar, the phone's own buttons and the keyboard. */
    static Rect free(TalkService s, WindowManager wm, int keys) {
        Rect scr = s.screen();
        int top = Island.statusBar(s, wm), left = 0, right = 0, bottom = 0;
        if (Build.VERSION.SDK_INT >= 30) try {
            // With gestures there are no buttons to keep free, and Android looks for its own gestures under any window.
            android.graphics.Insets i = wm.getCurrentWindowMetrics().getWindowInsets().getInsetsIgnoringVisibility(android.view.WindowInsets.Type.tappableElement());
            left = i.left; right = i.right; bottom = i.bottom;
        } catch (RuntimeException e) { Log.i(TalkService.TAG, "catcher: " + e); }
        else {
            int id = s.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            bottom = id > 0 ? s.getResources().getDimensionPixelSize(id) : 0;
        }
        Rect r = new Rect(scr.left + left, scr.top + top, scr.right - right, scr.bottom - bottom);
        if (keys >= 0) r.bottom = Math.min(r.bottom, keys);
        if (r.bottom < r.top + 40) r.bottom = r.top + 40;
        return r;
    }
}
