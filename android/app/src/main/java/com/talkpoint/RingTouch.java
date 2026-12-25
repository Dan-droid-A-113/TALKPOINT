package com.talkpoint;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;

/**
 * The part of the screen under Talkpoint's words. While words are showing, a swipe up stops whatever
 * is under way and hides them, a tap only puts them away, and holding it silences everything. The rest
 * of the time touches go straight through to the app below.
 */
final class RingTouch extends View {

    interface Actions { void away(); void tapped(); void silence(); void lift(float dy); void finger(boolean down); /** Whether that was one of Talkpoint's own taps, which should have reached the app. */ boolean own(); }

    private final WindowManager wm;
    private final WindowManager.LayoutParams lp;
    private final float dp;
    private final Actions act;
    private boolean taking, moved, held, own;
    private float from;
    private final Runnable hold = this::holding;

    RingTouch(Context c, WindowManager wm, Actions act) {
        super(c);
        this.wm = wm;
        this.act = act;
        dp = c.getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        lp = new WindowManager.LayoutParams(Math.round(64 * dp), Math.round(44 * dp), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags(false), PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        if (Build.VERSION.SDK_INT >= 34) lp.setCanPlayMoveAnimation(false);
        if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        wm.addView(this, lp);
    }

    private void holding() { held = true; act.lift(0); act.silence(); }

    private static int flags(boolean take) {
        return WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | (take ? 0 : WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
    }

    /** Take touches there, or let them through. */
    void take(boolean on, Rect at) {
        boolean moves = on && (lp.x != at.left || lp.y != at.top || lp.width != at.width() || lp.height != at.height());
        if (on == taking && !moves) return;
        taking = on;
        lp.flags = flags(on);
        if (moves) { lp.x = at.left; lp.y = at.top; lp.width = at.width(); lp.height = at.height(); }
        try { wm.updateViewLayout(this, lp); } catch (RuntimeException e) { Log.i(TalkService.TAG, "touch: " + e); }
    }

    boolean taking() { return taking; }

    void remove() { removeCallbacks(hold); try { wm.removeView(this); } catch (RuntimeException ignored) {} }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float dy = e.getRawY() - from;
        // A real finger comes from a touchscreen, which has a number of its own.
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) own = e.getDeviceId() <= 0 && act.own();
        if (own) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                from = e.getRawY();
                moved = held = false;
                act.finger(true);
                postDelayed(hold, 650);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (held) return true;
                if (Math.abs(dy) > ViewConfiguration.get(getContext()).getScaledTouchSlop()) { moved = true; removeCallbacks(hold); }
                if (moved) act.lift(Math.min(0, dy));
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(hold);
                act.finger(false);
                if (!held && moved && dy < -14 * dp) act.away(); else act.lift(0);
                if (!held && !moved) act.tapped();
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(hold);
                act.finger(false);
                act.lift(0);
                return true;
            default: return true;
        }
    }

    /** Above everything again that was added since. [feature: record action] */
    void raise() { try { wm.removeViewImmediate(this); wm.addView(this, lp); } catch (RuntimeException e) { Log.i(TalkService.TAG, "touch: " + e); } }
}
