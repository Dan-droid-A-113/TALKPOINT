package com.talkpoint;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.SeekBar;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How Talkpoint's own pages look, as he chose it on 27 December: white tiles on grey, black when they're on, on the grid of a home screen, with
 * the corners of the widgets on a Nothing phone (32, one cell round, two cells a pill). Everything that changes is made of dots: the eye, the
 * large words and the slider. One red dot says that the microphone is open. Here are the colours and the drawn things. [feature: controls page]
 */
final class Look {

    static final int INK = 0xFF000000, SOFT = 0xFF5C5C5C, PAPER = 0xFFDFDFDF, TILE = 0xFFFFFFFF, LINE = 0xFFE6E6E6, MIST = 0xFFEDEDED;
    /** On a black tile. */
    static final int LIGHT = 0xFFFFFFFF, DIM = 0xFFBDBDBD;
    static final int RED = 0xFFD71920;
    static final int ROUND = 32;
    static final String BACK = "M18 6 l-8 8 l8 8";

    private Look() {}

    enum State { LISTENS, SLEEPS, OFF }

    // ------------------------------------------------------------------ drawn things

    private static Paint line(int color, float wide) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(wide);
        p.setColor(color);
        return p;
    }
    private static Paint full(int color) { Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setColor(color); return p; }

    /** Talkpoint's eye out of dots: open with a red dot while it listens, closed while it sleeps, small and dim with the microphone off. */
    static final class Eye extends View {
        static final int SIDE = 17;
        private final float dp, size;
        private State state = State.OFF;
        Eye(Context c, float size) { super(c); dp = c.getResources().getDisplayMetrics().density; this.size = size; setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }
        void show(State s) { if (s != state) { state = s; invalidate(); } }
        /** 0: only the dot that's always there, 1: lit, 2: red, 3: dim. */
        static int dot(State s, int x, int y) {
            float a = x - SIDE / 2, b = y - SIDE / 2, r = (float) Math.sqrt(a * a + b * b);
            if (s == State.LISTENS) return r < 2.3f ? 2 : r > 5.4f && r < 7.65f ? 1 : 0;
            if (s == State.OFF) return r < 1.5f || r > 3.4f && r < 5.1f ? 3 : 0;
            float lid = 3.6f - a * a / 13.5f;                                                          // hangs down in the middle
            return Math.abs(a) < 8 && Math.abs(b - lid) < 0.95f ? 1 : 0;
        }
        @Override protected void onMeasure(int w, int h) { int px = Math.round(size * dp); setMeasuredDimension(px, px); }
        @Override protected void onDraw(Canvas c) {
            float step = getWidth() / (float) SIDE, r = step * 0.40f;
            Paint[] p = {full(0xFF262626), full(LIGHT), full(RED), full(0xFF8F8F8F)};
            for (int y = 0; y < SIDE; y++) for (int x = 0; x < SIDE; x++) {
                float a = x - SIDE / 2, b = y - SIDE / 2;
                if (a * a + b * b < 74) c.drawCircle((x + 0.5f) * step, (y + 0.5f) * step, r, p[dot(state, x, y)]);
            }
        }
    }

    /** A switch in a line. */
    static final class Toggle extends View {
        private final float dp;
        private final boolean on;
        Toggle(Context c, boolean on) { super(c); this.on = on; dp = c.getResources().getDisplayMetrics().density; setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }
        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(Math.round(54 * dp), Math.round(32 * dp)); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), e = dp;
            RectF pill = new RectF(e, e, w - e, h - e);
            c.drawRoundRect(pill, h / 2, h / 2, full(on ? INK : TILE));
            c.drawRoundRect(pill, h / 2, h / 2, line(on ? INK : 0xFF757575, 2 * dp));
            c.drawCircle(on ? w - h / 2 : h / 2, h / 2, (on ? 10 : 7) * dp, full(on ? LIGHT : 0xFF757575));
        }
    }

    /** The same for Android's own switch, on pages where it stands beside a sentence: what it runs on, or the part that moves. */
    static final class Part extends Drawable {
        private final float dp;
        private final boolean thumb;
        private boolean on;
        Part(Context c, boolean thumb) { dp = c.getResources().getDisplayMetrics().density; this.thumb = thumb; }
        @Override public int getIntrinsicWidth() { return Math.round((thumb ? 27 : 54) * dp); }
        @Override public int getIntrinsicHeight() { return Math.round(32 * dp); }
        @Override public boolean isStateful() { return true; }
        @Override protected boolean onStateChange(int[] all) {
            boolean now = false;
            for (int s : all) now |= s == android.R.attr.state_checked;
            if (now == on) return false;
            on = now;
            invalidateSelf();
            return true;
        }
        @Override public void draw(Canvas c) {
            RectF b = new RectF(getBounds());
            float h = b.bottom - b.top;
            if (thumb) { c.drawCircle((b.left + b.right) / 2 + (on ? -2.5f : 2.5f) * dp, (b.top + b.bottom) / 2, (on ? 10 : 7) * dp, full(on ? LIGHT : 0xFF757575)); return; }
            b.inset(dp, dp);
            c.drawRoundRect(b, h / 2, h / 2, full(on ? INK : TILE));
            c.drawRoundRect(b, h / 2, h / 2, line(on ? INK : 0xFF757575, 2 * dp));
        }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** An icon out of lines, in a box of 28 by 28. */
    static final class Icon extends View {
        private final Path path;
        private final float dp, size;
        private final int ink;
        Icon(Context c, String d, float size, int ink) { super(c); path = path(d); this.size = size; this.ink = ink; dp = c.getResources().getDisplayMetrics().density; setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }
        @Override protected void onMeasure(int w, int h) { int px = Math.round(size * dp); setMeasuredDimension(px, px); }
        @Override protected void onDraw(Canvas c) { float k = getWidth() / 28f; c.scale(k, k); c.drawPath(path, line(ink, 2)); }
    }

    /** A slider out of dots, one for each step. Everything else about it is Android's own, so it can be pulled, and read out. */
    static final class Dots extends SeekBar {
        private final float dp;
        private final int steps;
        Dots(Context c, int steps) { super(c); dp = c.getResources().getDisplayMetrics().density; this.steps = steps; setMax(steps); setBackground(null); setSplitTrack(false); }
        @Override protected void onDraw(Canvas c) {
            float a = getPaddingLeft(), wide = getWidth() - a - getPaddingRight(), step = wide / steps, y = getHeight() / 2f, r = Math.min(step * 0.36f, 7 * dp);
            for (int i = 0; i < steps; i++) c.drawCircle(a + (i + 0.5f) * step, y, r, full(i < getProgress() ? INK : 0xFFD4D4D4));
        }
    }

    /** A rounded sheet of one colour. */
    static final class Sheet extends Drawable {
        private final float round;
        private final Paint paint;
        Sheet(Context c, float round, int color) { this.round = round * c.getResources().getDisplayMetrics().density; paint = full(color); }
        @Override public void draw(Canvas c) { RectF b = new RectF(getBounds()); float r = Math.min(round, Math.min(b.right - b.left, b.bottom - b.top) / 2); c.drawRoundRect(b, r, r, paint); }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ------------------------------------------------------------------ icons

    private static final Pattern PIECE = Pattern.compile("[MmLlHhVvCcAaZz]|-?\\d*\\.?\\d+");

    /** Reads the way SVG writes a line: M, L, H, V, C, A and Z, large ones from the corner and small ones from where the pen is. Arcs aren't turned. */
    static Path path(String d) {
        Path p = new Path();
        List<String> t = new ArrayList<>();
        Matcher m = PIECE.matcher(d);
        while (m.find()) t.add(m.group());
        float x = 0, y = 0, sx = 0, sy = 0;
        char c = 'M';
        for (int i = 0; i < t.size(); ) {
            if (Character.isLetter(t.get(i).charAt(0))) { c = t.get(i++).charAt(0); if (c == 'Z' || c == 'z') { p.close(); x = sx; y = sy; continue; } }
            boolean rel = Character.isLowerCase(c);
            float ox = rel ? x : 0, oy = rel ? y : 0;
            switch (Character.toUpperCase(c)) {
                case 'M': x = ox + f(t, i++); y = oy + f(t, i++); p.moveTo(x, y); sx = x; sy = y; c = rel ? 'l' : 'L'; break;
                case 'L': x = ox + f(t, i++); y = oy + f(t, i++); p.lineTo(x, y); break;
                case 'H': x = ox + f(t, i++); p.lineTo(x, y); break;
                case 'V': y = oy + f(t, i++); p.lineTo(x, y); break;
                case 'C': { float a = ox + f(t, i++), b = oy + f(t, i++), e = ox + f(t, i++), g = oy + f(t, i++); x = ox + f(t, i++); y = oy + f(t, i++); p.cubicTo(a, b, e, g, x, y); break; }
                case 'A': { float rx = f(t, i++), ry = f(t, i++); i++; boolean far = f(t, i++) != 0, clock = f(t, i++) != 0; float tx = ox + f(t, i++), ty = oy + f(t, i++); arc(p, x, y, rx, ry, far, clock, tx, ty); x = tx; y = ty; break; }
                default: return p;
            }
        }
        return p;
    }
    private static float f(List<String> t, int i) { return i < t.size() ? Float.parseFloat(t.get(i)) : 0; }

    private static void arc(Path p, float x, float y, float rx, float ry, boolean far, boolean clock, float tx, float ty) {
        // On a circle of size 1: the middle lies beside the middle of the two ends.
        double ax = x / rx, ay = y / ry, bx = tx / rx, by = ty / ry, dx = bx - ax, dy = by - ay, q = dx * dx + dy * dy;
        if (q == 0) return;
        double s = Math.sqrt(Math.max(0, 1 / q - 0.25)), k = q > 4 ? Math.sqrt(q) / 2 : 1;                 // too far apart for this circle: a bigger one
        if (far == clock) s = -s;
        double cx = (ax + bx) / 2 - s * dy, cy = (ay + by) / 2 + s * dx;
        double from = Math.toDegrees(Math.atan2(ay - cy, ax - cx)), to = Math.toDegrees(Math.atan2(by - cy, bx - cx)), sweep = to - from;
        if (clock && sweep < 0) sweep += 360;
        if (!clock && sweep > 0) sweep -= 360;
        p.arcTo(new RectF((float) ((cx - k) * rx), (float) ((cy - k) * ry), (float) ((cx + k) * rx), (float) ((cy + k) * ry)), (float) from, (float) sweep);
    }
}
