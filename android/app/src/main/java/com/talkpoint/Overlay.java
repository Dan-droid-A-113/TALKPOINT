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
 * The see-through layer drawn over every app. It never takes touches; the small window under the
 * words that does is RingTouch.
 *
 * Everything is black and white at low opacity. Each line and label is white with a thin dark
 * halo, so it shows up on light and dark apps alike without shouting over them.
 *
 * What Talkpoint says and does right now is on the Island. If that can't be there, a plain pill with a ring in it
 * is drawn here instead.
 */
final class Overlay extends View {

    enum Mode { NONE, NUMBERS, CHOICES, GRID, WORDS }
    enum Ear { LISTENING, WORKING, SLEEPING, OFF }

    Mode mode = Mode.NONE;
    final List<Rect> items = new ArrayList<>();   // screen coordinates, label = index + 1
    final List<String> names = new ArrayList<>(); // WORDS: the words themselves, for apps that don't say where they are
    boolean inPlace;                              // WORDS: numbers sit on the words
    private boolean typing;
    final Rect grid = new Rect();
    boolean cursorShown;
    int cursorX, cursorY;
    boolean helpShown;

    private Ear ear = Ear.OFF;
    private float level;                 // 0..1, loudness of the voice right now
    private String status = "";
    private long statusAt;
    private static final long STATUS_MS = 3800, WARN_MS = 9000;
    private long statusFor = STATUS_MS;
    private boolean warning;             // black on white, and it stays longer
    private float lift;                  // following a finger that's swiping the words away
    private String speed = "";           // small, under the words, when that's switched on
    private long speedAt;
    /** Told when words appear and when they're gone, so touches can be taken only in between. */
    java.util.function.Consumer<Boolean> showing;
    private boolean wordsOn;
    private Island island;               // [feature: glass island]
    private String recording = "";       // [feature: record action] "Recording · 3", with a red mark in the ring's place. Held for a moment, that ends the recording

    void recording(String s) { recording = s; if (island != null) island.recording(s); invalidate(); }

    private final float dp;
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] loc = new int[2];
    private final RectF rf = new RectF();
    private final Rect wordsAt = new Rect();
    /** Where Talkpoint's own words were last drawn, so that the text reader doesn't read those. [feature: text reader] */
    Rect wordsAt() { return island != null ? island.at() : new Rect(wordsAt); }

    /** Where they can be touched. */
    Rect touchAt() {
        if (island != null) return island.at();
        int w = Math.round(230 * dp), x = (getWidth() - w) / 2;
        return new Rect(x, Math.round(18 * dp), x + w, Math.round(62 * dp));
    }

    boolean words() { return island != null ? island.words() : wordsOn; }

    /** The first line below the words at the top that something else can begin on. */
    int below() { return island != null ? island.below() : Math.round(72 * dp); }

    static final String[] HELP = {
            "Say “Talkpoint”, then",
            "text Dad I'll be late",
            "open Dad on WhatsApp",
            "call Mum, then yes or no",
            "search on YouTube corridor crew",
            "navigate to the airport",
            "show numbers, then a number",
            "tap Send, or open WhatsApp",
            "show grid, then 1 to 9, then tap",
            "scroll down, go back, go home",
            "type hello there, delete the last word",
            "answer call, hang up",
            "panic, to silence everything",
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

    /** The island takes over from the pill, or null: the pill is back. [feature: glass island] */
    void island(Island i) {
        island = i;
        if (i == null) { invalidate(); return; }
        status = "";
        i.ear(ear);
        i.typing(typing);
    }

    void setEar(Ear e) { ear = e; if (e != Ear.LISTENING) level = 0; if (island != null) island.ear(e); else invalidate(); }

    /** Keeps "Typing" on show for as long as everything said is written down. */
    void setTyping(boolean on) { typing = on; if (island != null) island.typing(on); else invalidate(); }

    void setLevel(float rmsDb) {
        // SpeechRecognizer reports roughly -2 (silence) to 10 (loud).
        float v = Math.max(0f, Math.min(1f, (rmsDb + 1f) / 10f));
        level = level * 0.5f + v * 0.5f;
        if (island != null) island.level(ear == Ear.LISTENING ? level : 0); else invalidate();
    }

    private void log(String s, boolean warn) { if (TalkService.testing() || TestRun.active(getContext()) || warn) android.util.Log.i(TalkService.TAG, (warn ? "warning: " : "say: ") + s); }

    /** What was heard. goesOn: these are live words, and more may follow. mine: they're surely for Talkpoint, not talk in the room. */
    void hear(String said, boolean goesOn, boolean mine) {
        String s = goesOn ? said + "…" : "“" + said + "”";
        if (island == null) { say(s); return; }
        log(s, false);
        island.hear(said, goesOn, mine);
    }

    /** What was asked for isn't done yet and may still be stopped, so what's said next is as big as an answer. */
    void turn() { if (island != null) island.turn(); }

    private String offered = "";

    /** The last message said: Say “pause”. Then that's an answer to it. */
    boolean offers(String said) {
        if (!offered.contains("ay “")) return false;
        String t = Fuzzy.normalize(said);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("“([^”]+)”").matcher(offered.substring(offered.indexOf("ay “")));
        while (m.find()) if (Fuzzy.normalize(m.group(1)).equals(t)) return true;
        return false;
    }

    void say(String s) {
        if (s != null && s.length() > 600) s = s.substring(0, 600) + "…";                // nobody reads more than that at the top
        offered = s == null ? "" : s;
        if (island != null) { log(s, false); island.say(s); return; }
        // The warning about the microphone isn't covered up by the next small message.
        if (warning && SystemClock.uptimeMillis() - statusAt < 2500) { queued = s; removeCallbacks(next); postDelayed(next, 2500); return; }
        show(s, false);
    }

    private String queued;
    private final Runnable next = () -> { String s = queued; queued = null; if (s != null && !s.isEmpty()) show(s, false); };

    /** Something the person has to notice, such as the microphone being on again. */
    void warn(String s) {
        if (island != null) { log(s, true); island.warn(s); return; }
        queued = null;
        show(s, true);
    }

    private void show(String s, boolean warn) {
        status = s == null ? "" : s;
        warning = warn;
        lift = 0;
        statusFor = warn ? WARN_MS : STATUS_MS;
        log(s, warn);
        statusAt = SystemClock.uptimeMillis();
        invalidate();
        postInvalidateDelayed(statusFor + 50);
        removeCallbacks(gone);
        if (!status.isEmpty()) wordsShow(true);
        postDelayed(gone, statusFor + 50);
    }

    private final Runnable gone = () -> wordsShow(false);

    void wordsShow(boolean on) { wordsOn = on; if (showing != null) showing.accept(on); }

    /** The words are taken away before their time. */
    void hideWords() {
        if (island != null) { island.away(); return; }
        status = "";
        queued = null;
        warning = false;
        lift = 0;
        speed = "";
        removeCallbacks(gone);
        invalidate();
        wordsShow(false);
    }

    /** A finger is on the words, or not any more. */
    void finger(boolean down) { if (island != null) island.finger(down); }

    void setLift(float dy) { lift = dy; if (island != null) island.lift(dy); else invalidate(); }

    void setSpeed(String s) { speed = s; speedAt = SystemClock.uptimeMillis(); if (island != null) island.note(s); else invalidate(); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { if (island != null) post(() -> { if (island != null) island.configure(); }); }

    private int pointed;                 // the number being asked about, drawn the other way round
    private long pointedUntil;

    /** "Did you mean 6?": makes that number stand out for a moment. 0 for none. */
    void point(int n, long ms) {
        pointed = n;
        pointedUntil = SystemClock.uptimeMillis() + ms;
        invalidate();
        if (n > 0) postDelayed(() -> invalidate(), ms + 50);
    }

    private final Rect outlined = new Rect();       // [feature: further down] this is the button that's meant

    void outline(Rect r) { if (r == null ? outlined.isEmpty() : outlined.equals(r)) return; if (r == null) outlined.setEmpty(); else outlined.set(r); invalidate(); }

    void clearMarks() {
        pointed = 0;
        mode = Mode.NONE;
        items.clear();
        names.clear();
        helpShown = false;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        getLocationOnScreen(loc);
        c.save();
        c.translate(-loc[0], -loc[1]);   // draw in screen coordinates
        if (mode == Mode.GRID) drawGrid(c);
        if (mode == Mode.NUMBERS || mode == Mode.CHOICES) drawItems(c);
        if (mode == Mode.WORDS && inPlace) drawWords(c);
        if (cursorShown && mode != Mode.GRID) drawCursor(c);   // the zoomed cell already marks the spot
        if (!outlined.isEmpty()) {                              // [feature: further down]
            rf.set(outlined);
            rf.inset(-4 * dp, -4 * dp);
            float r = Math.min(12 * dp, rf.height() / 2);
            halo.setStrokeWidth(5.5f * dp);
            line.setStrokeWidth(2.5f * dp);
            int was = line.getColor();
            line.setColor(0xF2FFFFFF);
            c.drawRoundRect(rf, r, r, halo);
            c.drawRoundRect(rf, r, r, line);
            line.setColor(was);
        }
        c.restore();
        if (mode == Mode.WORDS && !inPlace) drawWordList(c);
        if (helpShown) drawHelp(c);
        if (island == null) { drawEar(c); return; }
        c.translate(-loc[0], -loc[1]);
        island.rest(c);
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
            boolean asked = i + 1 == pointed && SystemClock.uptimeMillis() < pointedUntil;
            if (asked) {
                rf.set(r);
                halo.setStrokeWidth(4.5f * dp);
                line.setStrokeWidth(2.5f * dp);
                line.setColor(0xFFFFFFFF);
                c.drawRoundRect(rf, 6 * dp, 6 * dp, halo);
                c.drawRoundRect(rf, 6 * dp, 6 * dp, line);
                line.setColor(0x8CFFFFFF);
            }
            String label = String.valueOf(i + 1);
            float tw = text.measureText(label);
            float bw = Math.max(ts * 1.45f, tw + ts * 0.8f), bh = ts * 1.45f;
            float x = Math.max(0, r.left - 2 * dp), y = Math.max(0, r.top - 2 * dp);
            rf.set(x, y, x + bw, y + bh);
            if (asked) {
                rf.inset(-3 * dp, -3 * dp);
                fill.setColor(0xFFFFFFFF);
                c.drawRoundRect(rf, rf.height() / 2, rf.height() / 2, fill);
                int before = text.getColor();
                text.setColor(0xFF000000);
                c.drawText(label, rf.centerX(), rf.centerY() - (text.descent() + text.ascent()) / 2, text);
                text.setColor(before);
                continue;
            }
            fill.setColor(0xB8000000);       // black 72%
            c.drawRoundRect(rf, bh / 2, bh / 2, fill);
            line.setStrokeWidth(1 * dp);
            line.setColor(0x4DFFFFFF);
            c.drawRoundRect(rf, bh / 2, bh / 2, line);
            line.setColor(0x8CFFFFFF);
            c.drawText(label, rf.centerX(), rf.centerY() - (text.descent() + text.ascent()) / 2, text);
        }
    }

    /** A small number above the start of each word, so the words stay readable. */
    private void drawWords(Canvas c) {
        float ts = 11 * dp;
        text.setTextSize(ts);
        text.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        for (int i = 0; i < items.size(); i++) {
            Rect r = items.get(i);
            if (r.isEmpty()) continue;
            String label = String.valueOf(i + 1);
            float bh = ts * 1.3f, bw = Math.max(bh, text.measureText(label) + ts * 0.7f);
            rf.set(r.left, r.top - bh * 0.72f, r.left + bw, r.top + bh * 0.28f);
            fill.setColor(0xE0000000);
            c.drawRoundRect(rf, bh / 2, bh / 2, fill);
            c.drawText(label, rf.centerX(), rf.centerY() - (text.descent() + text.ascent()) / 2, text);
        }
    }

    /** The words with their numbers in a panel, wrapped like text. */
    private void drawWordList(Canvas c) {
        float pad = 16 * dp, lh = 30 * dp, w = Math.min(getWidth() - 24 * dp, 420 * dp), left = (getWidth() - w) / 2f, top = below();
        text.setTextAlign(Paint.Align.LEFT);
        for (int pass = 0; pass < 2; pass++) {          // first to measure, then to draw
            float x = left + pad, y = top + pad + lh * 0.7f;
            for (int i = 0; i < names.size(); i++) {
                String n = (i + 1) + " ", word = names.get(i);
                text.setTextSize(12 * dp);
                text.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
                float nw = text.measureText(n);
                text.setTextSize(17 * dp);
                text.setTypeface(Letters.of(getContext(), 500));
                float ww = text.measureText(word);
                if (x > left + pad && x + nw + ww > left + w - pad) { x = left + pad; y += lh; }
                if (pass == 1 && y < getHeight() - lh) {
                    text.setColor(0xF2FFFFFF);
                    c.drawText(word, x + nw, y, text);
                    text.setTextSize(12 * dp);
                    text.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
                    text.setColor(0xA6FFFFFF);
                    c.drawText(n, x, y, text);
                }
                x += nw + ww + 14 * dp;
            }
            if (pass == 0) {
                rf.set(left, top, left + w, Math.min(getHeight() - 8 * dp, y + lh * 0.3f + pad));
                fill.setColor(0xE0000000);
                c.drawRoundRect(rf, 14 * dp, 14 * dp, fill);
            }
        }
        text.setColor(0xF2FFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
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
        long age = SystemClock.uptimeMillis() - statusAt;
        // Microphone off: nothing is drawn, except the message that says so.
        boolean rec = !recording.isEmpty();
        if (ear == Ear.OFF && !rec && (status.isEmpty() || age >= statusFor)) return;
        boolean fresh = !status.isEmpty() && age < statusFor, showText = fresh || typing || rec, warn = warning && fresh;
        float cy = 40 * dp + lift * 0.6f, d = 30 * dp;
        text.setTextSize(14 * dp);
        text.setTypeface(Letters.of(getContext(), 500));
        String s = showText ? ellipsize(fresh ? status : rec ? recording : "Typing", getWidth() - 96 * dp) : "";
        float textW = showText ? text.measureText(s) + 18 * dp : 0;
        float w = d + textW;
        float left = (getWidth() - w) / 2f;
        rf.set(left, cy - d / 2, left + w, cy + d / 2);
        wordsAt.set((int) left, 0, (int) (left + w) + 1, (int) (cy + d / 2) + 1);
        fill.setColor(warn ? 0xF7FFFFFF : ear == Ear.SLEEPING ? 0x80000000 : 0xCC000000);
        c.drawRoundRect(rf, d / 2, d / 2, fill);

        float rx = left + d / 2;
        if (rec) mark(c, rx, cy, 9 * dp, 1, fill);
        int ink = warn ? 0xFF000000 : 0xE6FFFFFF;
        line.setColor(ear == Ear.SLEEPING ? 0x59FFFFFF : ink);
        line.setStrokeWidth(1.75f * dp);
        float base = 5 * dp;
        float rr = ear == Ear.LISTENING ? base + level * 6 * dp : base;
        if (!rec) c.drawCircle(rx, cy, rr, line);
        if (ear == Ear.OFF && !rec) c.drawLine(rx - base, cy + base, rx + base, cy - base, line);       // crossed out
        if (ear == Ear.WORKING && !rec) {
            fill.setColor(ink);
            c.drawCircle(rx, cy, base - 1.5f * dp, fill);
        }
        line.setColor(0x8CFFFFFF);
        if (showText) {
            text.setColor(warn ? 0xFF000000 : 0xF2FFFFFF);
            text.setTextAlign(Paint.Align.LEFT);
            c.drawText(s, left + d, cy - (text.descent() + text.ascent()) / 2, text);
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(0xF2FFFFFF);
        }
        if (!speed.isEmpty() && SystemClock.uptimeMillis() - speedAt < 6000) haloText(c, speed, getWidth() / 2f, cy + d / 2 + 11 * dp, 11 * dp, false);
    }

    /** "Recording": a red disc with a white square. [feature: record action] */
    static void mark(Canvas c, float x, float y, float r, float seen, Paint p) {
        p.setShader(null);
        p.setColor(Math.round(255 * seen) << 24 | 0xFF3B30);
        c.drawCircle(x, y, r, p);
        p.setColor(Math.round(245 * seen) << 24 | 0xFFFFFF);
        float q = r * 0.38f;
        c.drawRoundRect(x - q, y - q, x + q, y + q, r * 0.12f, r * 0.12f, p);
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
            text.setTypeface(Letters.of(getContext(), head ? 650 : 450));
            text.setColor(head ? 0xFFFFFFFF : 0xD9FFFFFF);
            c.drawText(HELP[i], left + pad, top + pad + lh * i + lh * 0.7f, text);
        }
        text.setColor(0xF2FFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
    }
}
