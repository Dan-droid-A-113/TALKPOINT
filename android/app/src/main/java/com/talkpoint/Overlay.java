package com.talkpoint;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * The see-through layer drawn over every app. It never takes touches.
 *
 * Everything is black and white at low opacity. Each line and label is white with a thin dark
 * halo, so it shows up on light and dark apps alike without shouting over them.
 */
final class Overlay extends View {

    enum Mode { NONE, NUMBERS, CHOICES, GRID }
    enum Ear { LISTENING, WORKING, SLEEPING, OFF }

    Mode mode = Mode.NONE;
    final List<Rect> items = new ArrayList<>();   // screen coordinates, label = index + 1
    final Rect grid = new Rect();
    boolean cursorShown;
    int cursorX, cursorY;
    boolean helpShown;

    private Ear ear = Ear.OFF;
    private float level;                 // 0..1, loudness of the voice right now
    private String status = "";
    private long statusAt;
    private static final long STATUS_MS = 3800;

    private final float dp;
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] loc = new int[2];
    private final RectF rf = new RectF();

    static final String[] HELP = {
            "Things to say",
            "show numbers, then a number",
            "tap Send, or open WhatsApp",
            "show grid, then 1 to 9, then tap",
            "scroll down, go back, go home",
            "type hello there, then send",
            "answer call, hang up",
            "go to sleep, then wake up",
    };

    Overlay(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        halo.setStyle(Paint.Style.STROKE);
        halo.setColor(0x59000000);           // black 35%
        line.setStyle(Paint.Style.STROKE);
        line.setColor(0x8CFFFFFF);           // white 55%
        text.setColor(0xF2FFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
    }

    void setEar(Ear e) { ear = e; if (e != Ear.LISTENING) level = 0; invalidate(); }

    void setLevel(float rmsDb) {
        // SpeechRecognizer reports roughly -2 (silence) to 10 (loud).
        float v = Math.max(0f, Math.min(1f, (rmsDb + 1f) / 10f));
        level = level * 0.5f + v * 0.5f;
        invalidate();
    }

    void say(String s) {
        status = s == null ? "" : s;
        statusAt = SystemClock.uptimeMillis();
        invalidate();
        postInvalidateDelayed(STATUS_MS + 50);
    }

    void clearMarks() {
        mode = Mode.NONE;
        items.clear();
        helpShown = false;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        getLocationOnScreen(loc);
        c.save();
        c.translate(-loc[0], -loc[1]);   // draw in screen coordinates
        if (mode == Mode.GRID) drawGrid(c);
        if (mode == Mode.NUMBERS || mode == Mode.CHOICES) drawItems(c);
        if (cursorShown && mode != Mode.GRID) drawCursor(c);   // the zoomed cell already marks the spot
        c.restore();
        if (helpShown) drawHelp(c);
        drawEar(c);
    }

    private void haloLine(Canvas c, float x1, float y1, float x2, float y2, float w) {
        halo.setStrokeWidth(w + 2 * dp);
        line.setStrokeWidth(w);
        c.drawLine(x1, y1, x2, y2, halo);
        c.drawLine(x1, y1, x2, y2, line);
    }

    private void haloText(Canvas c, String s, float x, float y, float size, boolean bold) {
        text.setTextSize(size);
        text.setTypeface(Typeface.create("sans-serif-condensed", bold ? Typeface.BOLD : Typeface.NORMAL));
        text.setShadowLayer(3 * dp, 0, 0, 0xB3000000);
        c.drawText(s, x, y - (text.descent() + text.ascent()) / 2, text);
        text.clearShadowLayer();
    }

    private void drawGrid(Canvas c) {
        Rect g = grid;
        // Dim everything outside the current cell a little, so zooming in reads clearly.
        fill.setColor(0x26000000);
        int w = 100000, h = 100000;   // far past any screen edge
        c.drawRect(0, 0, w, g.top, fill);
        c.drawRect(0, g.bottom, w, h, fill);
        c.drawRect(0, g.top, g.left, g.bottom, fill);
        c.drawRect(g.right, g.top, w, g.bottom, fill);

        float lw = 1.25f * dp;
        for (int i = 0; i <= 3; i++) {
            float x = g.left + g.width() * i / 3f, y = g.top + g.height() * i / 3f;
            haloLine(c, x, g.top, x, g.bottom, lw);
            haloLine(c, g.left, y, g.right, y, lw);
        }
        float size = Math.max(14 * dp, Math.min(26 * dp, g.height() / 9f));
        for (int i = 0; i < 9; i++) {
            Rect cell = cell(g, i + 1);
            haloText(c, String.valueOf(i + 1), cell.exactCenterX(), cell.exactCenterY(), size, false);
        }
    }

    static Rect cell(Rect g, int n) {
        int r = (n - 1) / 3, col = (n - 1) % 3;
        return new Rect(g.left + g.width() * col / 3, g.top + g.height() * r / 3,
                g.left + g.width() * (col + 1) / 3, g.top + g.height() * (r + 1) / 3);
    }

    private void drawItems(Canvas c) {
        boolean choices = mode == Mode.CHOICES;
        float ts = (choices ? 15 : 12) * dp;
        text.setTextSize(ts);
        text.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        for (int i = 0; i < items.size(); i++) {
            Rect r = items.get(i);
            if (choices) {
                rf.set(r);
                halo.setStrokeWidth(3.5f * dp);
                line.setStrokeWidth(1.5f * dp);
                c.drawRoundRect(rf, 6 * dp, 6 * dp, halo);
                c.drawRoundRect(rf, 6 * dp, 6 * dp, line);
            }
            String label = String.valueOf(i + 1);
            float tw = text.measureText(label);
            float bw = Math.max(ts * 1.45f, tw + ts * 0.8f), bh = ts * 1.45f;
            float x = Math.max(0, r.left - 2 * dp), y = Math.max(0, r.top - 2 * dp);
            rf.set(x, y, x + bw, y + bh);
            fill.setColor(0xB8000000);       // black 72%
            c.drawRoundRect(rf, bh / 2, bh / 2, fill);
            line.setStrokeWidth(1 * dp);
            line.setColor(0x4DFFFFFF);
            c.drawRoundRect(rf, bh / 2, bh / 2, line);
            line.setColor(0x8CFFFFFF);
            c.drawText(label, rf.centerX(), rf.centerY() - (text.descent() + text.ascent()) / 2, text);
        }
    }

    private void drawCursor(Canvas c) {
        float r = 13 * dp;
        halo.setStrokeWidth(4.5f * dp);
        line.setStrokeWidth(2 * dp);
        line.setColor(0xE6FFFFFF);
        c.drawCircle(cursorX, cursorY, r, halo);
        c.drawCircle(cursorX, cursorY, r, line);
        line.setColor(0x8CFFFFFF);
        fill.setColor(0xF2FFFFFF);
        c.drawCircle(cursorX, cursorY, 3 * dp, fill);
        halo.setStrokeWidth(1.5f * dp);
        c.drawCircle(cursorX, cursorY, 3.5f * dp, halo);
    }

    /**
     * The one bold element: a ring at the top that swells with your voice, so you can see
     * the phone hearing you even when your voice is weak. Words appear beside it briefly.
     */
    private void drawEar(Canvas c) {
        if (ear == Ear.OFF) return;
        long age = SystemClock.uptimeMillis() - statusAt;
        boolean showText = !status.isEmpty() && age < STATUS_MS;
        float cy = 40 * dp, d = 30 * dp;
        text.setTextSize(14 * dp);
        text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        String s = showText ? ellipsize(status, getWidth() - 96 * dp) : "";
        float textW = showText ? text.measureText(s) + 18 * dp : 0;
        float w = d + textW;
        float left = (getWidth() - w) / 2f;
        rf.set(left, cy - d / 2, left + w, cy + d / 2);
        fill.setColor(ear == Ear.SLEEPING ? 0x80000000 : 0xCC000000);
        c.drawRoundRect(rf, d / 2, d / 2, fill);

        float rx = left + d / 2;
        line.setColor(ear == Ear.SLEEPING ? 0x59FFFFFF : 0xE6FFFFFF);
        line.setStrokeWidth(1.75f * dp);
        float base = 5 * dp;
        float rr = ear == Ear.LISTENING ? base + level * 6 * dp : base;
        c.drawCircle(rx, cy, rr, line);
        if (ear == Ear.WORKING) {
            fill.setColor(0xE6FFFFFF);
            c.drawCircle(rx, cy, base - 1.5f * dp, fill);
        }
        line.setColor(0x8CFFFFFF);
        if (showText) {
            text.setColor(0xF2FFFFFF);
            text.setTextAlign(Paint.Align.LEFT);
            c.drawText(s, left + d, cy - (text.descent() + text.ascent()) / 2, text);
            text.setTextAlign(Paint.Align.CENTER);
        }
    }

    private String ellipsize(String s, float max) {
        if (text.measureText(s) <= max) return s;
        while (s.length() > 1 && text.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    private void drawHelp(Canvas c) {
        float pad = 20 * dp, lh = 26 * dp;
        float w = Math.min(getWidth() - 32 * dp, 340 * dp);
        float h = pad * 2 + lh * HELP.length;
        float left = (getWidth() - w) / 2f, top = (getHeight() - h) / 2f;
        rf.set(left, top, left + w, top + h);
        fill.setColor(0xE0000000);
        c.drawRoundRect(rf, 14 * dp, 14 * dp, fill);
        text.setTextAlign(Paint.Align.LEFT);
        for (int i = 0; i < HELP.length; i++) {
            boolean head = i == 0;
            text.setTextSize((head ? 17 : 15) * dp);
            text.setTypeface(Typeface.create("sans-serif", head ? Typeface.BOLD : Typeface.NORMAL));
            text.setColor(head ? 0xFFFFFFFF : 0xD9FFFFFF);
            c.drawText(HELP[i], left + pad, top + pad + lh * i + lh * 0.7f, text);
        }
        text.setColor(0xF2FFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
    }
}
