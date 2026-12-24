package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Build;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;

/**
 * A small power button in the top left corner, before the clock. One tap turns Talkpoint off
 * completely, without a word. Holding it lets it be dragged somewhere else.
 *
 * [feature: kill button] Everything about it is here.
 */
final class KillButton extends View {

    private static final String PREF_X = "kill_x", PREF_Y = "kill_y";

    private final WindowManager wm;
    private final WindowManager.LayoutParams lp;
    private final float dp;
    private final Runnable kill;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();
    private boolean pressed, dragging, moved;
    private float downX, downY;
    private int startX, startY;
    private final Runnable hold = () -> { dragging = true; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); invalidate(); };

    KillButton(Context c, WindowManager wm, Runnable kill) {
        super(c);
        this.wm = wm;
        this.kill = kill;
        dp = c.getResources().getDisplayMetrics().density;
        setContentDescription("Turn Talkpoint off");
        SharedPreferences p = prefs(c);
        lp = new WindowManager.LayoutParams(px(34), px(38), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = p.getInt(PREF_X, 0);
        lp.y = p.getInt(PREF_Y, 0);
        if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeCap(Paint.Cap.ROUND);
        wm.addView(this, lp);
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE); }

    private int px(float v) { return Math.round(v * dp); }

    void remove() { removeCallbacks(hold); try { wm.removeView(this); } catch (RuntimeException ignored) {} }

    /** Above everything again that was added since. [feature: record action] */
    void raise() { try { wm.removeViewImmediate(this); wm.addView(this, lp); } catch (RuntimeException e) { Log.i(TalkService.TAG, "kill button: " + e); } }

    /** Its middle on the screen, for tests. */
    String where() { int[] at = new int[2]; getLocationOnScreen(at); return (at[0] + getWidth() / 2) + " " + (at[1] + getHeight() / 2); }

    @Override protected void onDraw(Canvas c) {
        float x = getWidth() / 2f, y = getHeight() / 2f, r = 9.5f * dp;
        fill.setColor(pressed || dragging ? 0xE6D32F2F : 0x8C000000);
        c.drawCircle(x, y, r, fill);
        ring.setStrokeWidth(1f * dp);
        ring.setColor(0x73FFFFFF);
        c.drawCircle(x, y, r, ring);
        ring.setStrokeWidth(1.5f * dp);
        ring.setColor(0xF2FFFFFF);
        float s = 4.2f * dp;
        arc.set(x - s, y - s, x + s, y + s);
        c.drawArc(arc, -52, 284, false, ring);
        c.drawLine(x, y - s - 0.6f * dp, x, y - 0.4f * dp, ring);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                downY = e.getRawY();
                startX = lp.x;
                startY = lp.y;
                pressed = true;
                dragging = moved = false;
                postDelayed(hold, 500);
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging) {
                    lp.x = Math.max(0, startX + Math.round(dx));
                    lp.y = Math.max(0, startY + Math.round(dy));
                    try { wm.updateViewLayout(this, lp); } catch (RuntimeException ex) { Log.i(TalkService.TAG, "kill button: " + ex); }
                } else if (Math.hypot(dx, dy) > ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                    moved = true;                          // a swipe, not a tap
                    pressed = false;
                    removeCallbacks(hold);
                }
                break;
            case MotionEvent.ACTION_UP:
                removeCallbacks(hold);
                if (dragging) prefs(getContext()).edit().putInt(PREF_X, lp.x).putInt(PREF_Y, lp.y).apply();
                else if (pressed && !moved) { pressed = false; invalidate(); performClick(); kill.run(); return true; }
                pressed = dragging = false;
                break;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(hold);
                pressed = dragging = false;
                break;
            default:
        }
        invalidate();
        return true;
    }

    @Override public boolean performClick() { return super.performClick(); }
}
