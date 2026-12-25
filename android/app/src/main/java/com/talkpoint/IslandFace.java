package com.talkpoint;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;

/**
 * How the island looks and moves: a piece of glass that grows out of a small circle into the big panel and back. The glass is clear,
 * without any tint or colour: the page itself is seen through it, bent at the edge (Lens), and fades only right behind the letters. Or
 * it's frosted all over. The eye in it says what Talkpoint is doing: open, wider with your voice, looking around, closed.
 *
 * Frosted glass says it with a breath of colour as well: none when it's awake, cool when it's listening, warm when it's thinking, and
 * dim when it's asleep.
 *
 * Everything is in screen pixels. It knows nothing of windows, which are Island's business. [feature: glass island]
 */
final class IslandFace {

    /** In dp. The circle sits just under the status bar, so it covers neither the camera, the clock nor the kill button. */
    static final float CIRCLE = 32, STRIP = 34, PANEL = 212, EDGE = 12, GAP = 4, RIM = 5;
    /** With the dynamic island off it stays as small as the plain capsule was, and as high up as the camera lets it. */
    static final float SMALL = 30, SMALL_AT = 25, AROUND = 14, BESIDE = 14;            // BESIDE: from the middle of the eye to the words
    private static final float ROUND = 34, WIDEST = 560, PAD = 22, HEAD = 27, WORDS_AT = 51;

    private static final class Look {
        final int glow, ink;
        final float tint, light, glass;           // colour over all of it, light inside it, how much of it there is
        Look(int glow, int ink, float tint, float light, float glass) { this.glow = glow; this.ink = ink; this.tint = tint; this.light = light; this.glass = glass; }
    }

    private static final Look[] DARK = {                                                  // in the order of IslandPlan.Mood
            new Look(0xAEB4C0, 0xD5D9E1, 0, 0, 0.9f), new Look(0x8790A2, 0xD3D8E2, 0.05f, 0.03f, 0.74f), new Look(0xFFFFFF, 0xF6F8FC, 0, 0.07f, 1),
            new Look(0x7FC1FF, 0xCBE6FF, 0.07f, 0.24f, 1), new Look(0xFFC27A, 0xFFE3BF, 0.07f, 0.22f, 1)};
    private static final Look[] LIGHT = {
            new Look(0x8A919E, 0x5B6270, 0, 0, 0.9f), new Look(0x7C8698, 0x4F5768, 0.05f, 0.05f, 0.78f), new Look(0xFFFFFF, 0x1C2027, 0, 0.10f, 1),
            new Look(0x4AA5F2, 0x1B5F9E, 0.07f, 0.22f, 1), new Look(0xF2A63C, 0x8E5508, 0.08f, 0.24f, 1)};

    /** Clear glass has no colour, whatever it's doing. */
    private static final Look[] CLEAR_DARK = {new Look(0xFFFFFF, 0xD5D9E1, 0, 0, 0.9f), new Look(0xFFFFFF, 0xE6E8EC, 0, 0, 0.8f), new Look(0xFFFFFF, 0xFFFFFF, 0, 0, 1), new Look(0xFFFFFF, 0xFFFFFF, 0, 0, 1), new Look(0xFFFFFF, 0xFFFFFF, 0, 0, 1)};
    private static final Look[] CLEAR_LIGHT = {new Look(0xFFFFFF, 0x5B6270, 0, 0, 0.9f), new Look(0xFFFFFF, 0x3A3F48, 0, 0, 0.8f), new Look(0xFFFFFF, 0x15171B, 0, 0, 1), new Look(0xFFFFFF, 0x15171B, 0, 0, 1), new Look(0xFFFFFF, 0x15171B, 0, 0, 1)};

    /** Moves the way things do: quickly at first, then it settles. It can be sent elsewhere at any moment. */
    private static final class Spring {
        float at, to, speed, stiff = 300, damp = 34;
        void feel(float stiffness, float bounce) { stiff = stiffness; damp = 2 * bounce * (float) Math.sqrt(stiffness); }
        void step(float dt) {
            for (; dt > 0; dt -= 0.004f) { float t = Math.min(dt, 0.004f); speed += (stiff * (to - at) - damp * speed) * t; at += speed * t; }
            if (Math.abs(to - at) < 0.3f && Math.abs(speed) < 8) jump();
        }
        void jump() { at = to; speed = 0; }
        boolean still() { return at == to && speed == 0; }
    }

    /** Something that comes and goes, 0 to 1. */
    private static final class Fade {
        float at, to;
        void step(float dt, float in, float out) { float d = dt / (to > at ? in : out); at = to > at ? Math.min(to, at + d) : Math.max(to, at - d); }
        float soft() { return at * at * (3 - 2 * at); }
        boolean still() { return at == to; }
    }

    private final float dp, sp;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), pic = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG), big = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private final RectF box = new RectF(), edge = new RectF();
    private final RectF full = new RectF();               // the panel when it's open

    private final Spring w = new Spring(), h = new Spring(), up = new Spring();
    private final Fade panel = new Fade(), strip = new Fade(), swap = new Fade(), open = new Fade(), busy = new Fade(), off = new Fade(), turned = new Fade(), backdrop = new Fade(), here = new Fade(), red = new Fade(), blind = new Fade();
    private float cx, top, stripWide, voice, voiceTo, clear;
    private float circle = CIRCLE, stripHigh = STRIP;     // in dp
    private boolean little;                               // the dynamic island is off: it never gets bigger than the capsule
    private StaticLayout two;                             // words that need two lines in it, or null
    private float glowR, glowG, glowB, inkR, inkG, inkB, tint, light, glass;       // on their way from one mood to the next
    private boolean dark = true, placed, held, stripEnd;      // stripEnd: of live words, the newest ones count
    private long last, clock;

    private IslandPlan.Form form = IslandPlan.Form.CIRCLE;
    private IslandPlan.Mood mood = IslandPlan.Mood.OFF;
    private String stripWords = "", said = "", answer = "", label = "", note = "";
    private StaticLayout saidBig, answerBig;
    private CharSequence saidSmall = "";

    private Shader baseShader, sheenShader, rimShader, bandShader, grainShader, glowShader;
    private boolean edged = true;                          // clear, instead of frosted all over
    private int glowOf;
    private Behind back, backBefore;                       // what's behind the glass, on its way from one to the next
    private final Lens lens;                               // null when Android is too old for it

    /** A picture of the page, where it belongs on the screen. */
    private static final class Behind {
        final BitmapShader soft;
        final Lens.Pictures lens;
        Behind(Frost.Page p) {
            soft = lies(p.soft, p.at);
            lens = p.near == null || Build.VERSION.SDK_INT < 33 ? null : new Lens.Pictures(lies(p.near, p.at), soft, p.at.left, p.at.top, p.at.width() / (float) p.soft.getWidth(), p.at.height() / (float) p.soft.getHeight());
        }
    }

    private static BitmapShader lies(Bitmap b, Rect at) {
        BitmapShader sh = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        if (Build.VERSION.SDK_INT >= 33) sh.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        Matrix m = new Matrix();
        m.setScale(at.width() / (float) b.getWidth(), at.height() / (float) b.getHeight());
        m.postTranslate(at.left, at.top);
        sh.setLocalMatrix(m);
        return sh;
    }

    private int clearness = IslandPlan.CLEAR;              // how see-through clear glass is, in percent

    int clearness() { return clearness; }
    void clearness(int c) { clearness = Math.max(0, Math.min(IslandPlan.CLEAREST, c)); }

    /** How much haze lies over the page: the same everywhere, so that there's never a patch behind the letters. */
    private float haze() { return 1 - clearness / 100f; }

    IslandFace(float density, float fontScale, Typeface bigLetters, Typeface smallLetters) {
        dp = density;
        sp = density * Math.max(0.9f, Math.min(1.25f, fontScale));
        lens = lens();
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        small.setTypeface(smallLetters);
        big.setTypeface(bigLetters);
        big.setLetterSpacing(-0.01f);
        w.at = w.to = h.at = h.to = CIRCLE * dp;
        up.feel(300, 0.9f);
        colour(1);
        theme(true);
    }

    private static Lens lens() {
        if (Build.VERSION.SDK_INT < 33) return null;
        try { return new Lens(); } catch (RuntimeException e) { Log.w(TalkService.TAG, "glass: no lens", e); return null; }
    }

    // ------------------------------------------------------------------ where it is

    void place(int width, int height, int statusBar) { place(width, height, statusBar, 0); }

    /** camera: how far down a camera in the middle of the upper edge reaches, or 0. Only the small capsule is near enough to it for that to matter. */
    void place(int width, int height, int statusBar, int camera) {
        cx = width / 2f;
        top = statusBar + GAP * dp;
        if (little) top = Math.max(SMALL_AT * dp, Math.min(top, camera > 0 ? camera + 1.5f * dp : 0));
        float wide = Math.min(width - 2 * EDGE * dp, WIDEST * dp), high = little ? highest() : Math.min(PANEL * dp, Math.max(120 * dp, height * 0.62f - top));
        full.set(cx - wide / 2, top, cx + wide / 2, top + high);
        saidBig = answerBig = null;
        placed = true;
        aim();
        if (form == IslandPlan.Form.CIRCLE) { w.jump(); h.jump(); }
    }

    /** The dynamic island is off, so it never opens: a small circle and a small capsule. */
    void little(boolean on) { little = on; circle = on ? SMALL : CIRCLE; stripHigh = on ? SMALL : STRIP; two = null; if (form == IslandPlan.Form.CIRCLE) { w.at = w.to = h.at = h.to = circle * dp; } }

    /** The small capsule with two lines in it. */
    private float highest() { small.setTextSize(letters()); return SMALL * dp + (small.descent() - small.ascent()) * 1.04f; }

    private float letters() { return (little ? 14 : 14.5f) * sp; }

    /** The panel when it's all the way open. */
    void whole(Rect r) { full.round(r); }

    /** The part of the page that's needed for the glass. Around the small capsule it's a little more, so that the haze in it knows what's beside it. */
    void needs(Rect r) { full.round(r); if (little) r.inset(0, -Math.round(AROUND * dp)); }

    /** So much of that, above and below, is only beside the glass. */
    int beside() { return little ? Math.round(AROUND * dp) : 0; }

    /** What can be touched, or has words on it: the shape it's going to have, not the one on the way. */
    void area(Rect r) {
        float x = Math.max(w.to, 64 * dp) / 2, y = form == IslandPlan.Form.PANEL ? 0 : 8 * dp;
        r.set(Math.round(cx - x), Math.round(top - y), Math.round(cx + x), Math.round(top + h.to + y));
    }

    /** Where something else can begin without lying on the island while that's small. */
    int below() { return Math.round(top + (stripHigh + 8) * dp); }

    /** How far down it can reach. */
    float bottom() { return full.bottom; }

    void theme(boolean night) {
        if (night == dark && baseShader != null) return;
        dark = night;
        int[] base = dark ? new int[] {0xD9343A46, 0xE012151C} : new int[] {0xEBFFFFFF, 0xDFEDF1F7};
        baseShader = new LinearGradient(0, 0, 0, 1, base[0], base[1], Shader.TileMode.CLAMP);
        // Light falls on it from the top left.
        sheenShader = new LinearGradient(0, 0, 1, 1, dark ? new int[] {0x24FFFFFF, 0x08FFFFFF, 0x00FFFFFF, 0x10FFFFFF} : new int[] {0x8CFFFFFF, 0x1FFFFFFF, 0x00FFFFFF, 0x4DFFFFFF}, new float[] {0, 0.34f, 0.62f, 1}, Shader.TileMode.CLAMP);
        rimShader = new LinearGradient(0, 0, 0, 1, dark ? new int[] {0x99FFFFFF, 0x26FFFFFF, 0x1FFFFFFF, 0x4DFFFFFF} : new int[] {0xFFFFFFFF, 0x99FFFFFF, 0x66FFFFFF, 0xCCFFFFFF}, new float[] {0, 0.3f, 0.7f, 1}, Shader.TileMode.CLAMP);
        // The same light on the thick edge of clear glass: where it comes in and where it leaves, and next to none in between.
        bandShader = new LinearGradient(0, 0, 1, 1, dark ? new int[] {0xF2FFFFFF, 0x59FFFFFF, 0x2EFFFFFF, 0x59FFFFFF, 0xD9FFFFFF} : new int[] {0xFFFFFFFF, 0xA6FFFFFF, 0x80FFFFFF, 0xA6FFFFFF, 0xFFFFFFFF}, new float[] {0, 0.28f, 0.5f, 0.72f, 1}, Shader.TileMode.CLAMP);
        // What makes it frosted and not just see-through: a fine grain, the same every time.
        int n = 72;
        int[] dots = new int[n * n];
        java.util.Random dice = new java.util.Random(7);
        for (int i = 0; i < dots.length; i++) { int a = (int) (Math.abs(dice.nextGaussian()) * (dark ? 11 : 8)); dots[i] = Math.min(a, 34) << 24 | (dark || dice.nextInt(3) == 0 ? 0xFFFFFF : 0x2A3140); }
        BitmapShader g = new BitmapShader(Bitmap.createBitmap(dots, n, n, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        m.setScale(Math.max(1, dp * 0.5f), Math.max(1, dp * 0.5f));
        g.setLocalMatrix(m);
        grainShader = g;
        colour(1);
    }

    // ------------------------------------------------------------------ what it shows

    /** Takes over what the plan says. How it gets there is up to step(). */
    void show(IslandPlan p, IslandPlan.Mood now) {
        mood = now;
        label = IslandPlan.name(now);
        open.to = now == IslandPlan.Mood.ASLEEP ? 0 : 1;
        busy.to = now == IslandPlan.Mood.THINKING ? 1 : 0;
        off.to = now == IslandPlan.Mood.OFF ? 1 : 0;
        form = p.form;
        here.to = now == IslandPlan.Mood.OFF && form == IslandPlan.Form.CIRCLE ? 0 : 1;            // with the microphone off there's nothing to see
        if (red.to > 0) here.to = 1;                       // [feature: record action] but its red mark
        // While it shrinks it keeps the words it had, and they fade.
        if (form == IslandPlan.Form.PANEL) {
            String s = p.live ? p.heard + "…" : p.heard.isEmpty() ? "" : "“" + p.heard + "”";
            if (!s.equals(said)) { said = s; saidBig = null; }
            if (!p.text.isEmpty() && !p.text.equals(answer)) { answer = p.text; answerBig = null; }
            swap.to = p.text.isEmpty() ? 0 : 1;
            if (panel.at == 0) swap.at = swap.to;
        } else if (form == IslandPlan.Form.STRIP) { stripWords = p.live ? p.text + "…" : p.text; stripEnd = p.live; }
        turned.to = p.warning ? 1 : 0;
        aim();
    }

    private void aim() {
        if (!placed) return;
        small.setTextSize(letters());
        float was = w.to;
        switch (form) {
            case CIRCLE: w.to = h.to = circle * dp; break;
            case STRIP: {
                float need = small.measureText(stripWords) + (stripHigh + (little ? 14 : 16)) * dp;
                two = null;
                h.to = stripHigh * dp;
                if (little && need > full.width() && !stripEnd) need = twoLines(full.width());
                w.to = stripWide = Math.min(full.width(), need);
                break;
            }
            default: w.to = full.width(); h.to = full.height();
        }
        boolean grows = w.to > w.at + 1 || h.to > h.at + 1;
        if (grows) { w.feel(form == IslandPlan.Form.PANEL ? 250 : 340, 0.80f); h.feel(form == IslandPlan.Form.PANEL ? 200 : 340, 0.84f); }
        else if (was != w.to || form == IslandPlan.Form.CIRCLE) { w.feel(330, 0.96f); h.feel(400, 1f); }
    }

    /** Too long for one line: the small capsule gets a second one, and what's still too long ends with "…". Returns how wide it has to be then. */
    private float twoLines(float most) {
        TextPaint p = new TextPaint(small);
        p.setTextSize(letters());
        float beside = full.height() / 2 + (BESIDE + 18) * dp;                          // the round end with the eye in it, and the other one
        int room = Math.max(1, Math.round(most - beside));
        two = StaticLayout.Builder.obtain(stripWords, 0, stripWords.length(), p, room).setIncludePad(false).setLineSpacing(0, 1.04f).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED).build();
        float wide = 0;
        for (int i = 0; i < two.getLineCount(); i++) wide = Math.max(wide, two.getLineRight(i));
        h.to = full.height();
        return wide + beside;
    }

    /** The voice right now, 0 to 1. Returns whether that's worth drawing again. */
    boolean voice(float level) { float d = Math.abs(level - voiceTo); if (d < 0.04f && level != 0) return false; voiceTo = level; return d > 0; }

    /** Follows a finger that's swiping it away. 0: let go. */
    void lift(float dy) { up.to = dy; if (dy != 0) up.jump(); }
    void note(String s) { note = s; }

    /** A red mark takes the eye's place while something is being recorded. [feature: record action] */
    void recording(boolean on) { red.to = on ? 1 : 0; here.to = on || mood != IslandPlan.Mood.OFF || form != IslandPlan.Form.CIRCLE ? 1 : 0; }

    IslandPlan.Mood mood() { return mood; }

    private boolean turning, turnTo;

    /** White words turn into dark ones or the other way round, halfway through the change to the new page behind them. */
    void turn(boolean night) { turnTo = night; turning = night != dark; }

    /** Clear at its edge, or frosted all over. */
    void edged(boolean on) { edged = on; colour(1); }

    /** 0 when nothing behind it is blurred, 1 when all of it is: then the glass itself can be thinner. */
    void clear(float c) { clear = c; }

    /** What's behind the panel. null when there's nothing to be seen through it yet, or any more. */
    void behind(Frost.Page p) {
        backBefore = p == null ? null : back;
        back = p == null ? null : new Behind(p);
        backdrop.at = 0;
        backdrop.to = p == null ? 0 : 1;
        if (p != null) blind.to = 0;
        if (p == null && turning) { turning = false; theme(turnTo); }
    }

    /** There's no picture of the page to be had, for example in an app that forbids them: the letters get something plain behind them. */
    void blind(boolean on) { blind.to = on ? 1 : 0; }

    boolean hasBehind() { return back != null; }

    // ------------------------------------------------------------------ moving

    /** The eye stops looking around. */
    void hold(boolean on) { held = on; }

    /** It isn't moving, so the time until it does again doesn't count. */
    void pause() { last = 0; }

    /** Moves everything on to this moment. True while something is still on its way. */
    boolean step(long now, boolean animated) {
        float dt = last == 0 ? 0 : Math.min(0.05f, Math.max(0, now - last) / 1000f);
        last = now;
        clock = now;
        if (!animated) {
            w.jump(); h.jump(); up.jump();
            dt = 1;
        }
        w.step(dt);
        h.step(dt);
        up.step(dt);
        panel.to = form == IslandPlan.Form.PANEL && h.at > full.height() * 0.5f ? 1 : 0;
        strip.to = form == IslandPlan.Form.STRIP && Math.abs(w.at - w.to) < w.to * 0.3f ? 1 : 0;
        panel.step(dt, 0.20f, 0.09f);
        strip.step(dt, 0.14f, 0.07f);
        swap.step(dt, 0.24f, 0.12f);
        open.step(dt, 0.22f, 0.30f);
        busy.step(dt, 0.24f, 0.20f);
        off.step(dt, 0.15f, 0.15f);
        turned.step(dt, 0.12f, 0.12f);
        backdrop.step(dt, 0.16f, 0.1f);
        blind.step(dt, 0.16f, 0.12f);
        if (turning && backdrop.at >= 0.5f) { turning = false; theme(turnTo); }
        red.step(dt, 0.2f, 0.2f);
        if (form != IslandPlan.Form.CIRCLE) here.at = 1; else if (w.still() && h.still()) here.step(dt, 0.3f, 0.6f);
        if (backdrop.at == 1) backBefore = null;
        voice += (voiceTo - voice) * Math.min(1, dt * 14);
        if (Math.abs(voiceTo - voice) < 0.01f) voice = voiceTo;
        boolean colours = colour(Math.min(1, dt * 9));
        return !(w.still() && h.still() && panel.still() && strip.still() && swap.still() && open.still() && busy.still() && off.still() && turned.still() && backdrop.still() && blind.still() && here.still() && red.still() && up.still() && voice == voiceTo && !colours) || busy.at > 0 && !held;
    }

    /** 0 while it's a circle, 1 when the panel is all the way open. */
    float grown() { return form == IslandPlan.Form.PANEL ? Math.max(0, Math.min(1, Math.min(w.at / full.width(), h.at / full.height()))) : 0; }

    boolean circle() { return form == IslandPlan.Form.CIRCLE && w.at < (circle + 0.7f) * dp && h.at < (circle + 0.7f) * dp && panel.at == 0 && strip.at == 0; }

    private boolean colour(float k) {
        Look l = (edged ? dark ? CLEAR_DARK : CLEAR_LIGHT : dark ? DARK : LIGHT)[mood.ordinal()];
        float far = 0;
        far = Math.max(far, Math.abs(glowR - (glowR = near(glowR, l.glow >> 16 & 255, k)))); far = Math.max(far, Math.abs(glowG - (glowG = near(glowG, l.glow >> 8 & 255, k)))); far = Math.max(far, Math.abs(glowB - (glowB = near(glowB, l.glow & 255, k))));
        far = Math.max(far, Math.abs(inkR - (inkR = near(inkR, l.ink >> 16 & 255, k)))); far = Math.max(far, Math.abs(inkG - (inkG = near(inkG, l.ink >> 8 & 255, k)))); far = Math.max(far, Math.abs(inkB - (inkB = near(inkB, l.ink & 255, k))));
        tint = near(tint, l.tint, k, 0.002f);
        light = near(light, l.light, k, 0.004f);
        float g = glass;
        glass = near(glass, l.glass, k, 0.004f);
        return far > 0 || g != glass;
    }

    private static float near(float at, float to, float k) { return near(at, to, k, 1.5f); }
    private static float near(float at, float to, float k, float enough) { return Math.abs(to - at) < enough ? to : at + (to - at) * k; }

    // ------------------------------------------------------------------ drawing

    private static int colour(float r, float g, float b, float a) { return Math.round(Math.max(0, Math.min(1, a)) * 255) << 24 | Math.round(r) << 16 | Math.round(g) << 8 | Math.round(b); }
    private static float mix(float a, float b, float k) { return a + (b - a) * k; }
    private static float smooth(float x) { x = Math.max(0, Math.min(1, x)); return x * x * (3 - 2 * x); }

    void draw(Canvas c) {
        if (!placed) return;
        float swell = form == IslandPlan.Form.CIRCLE && mood != IslandPlan.Mood.ASLEEP ? voice * 3 * dp : 0;
        float wide = w.at + swell, high = h.at + swell, y = top - swell / 2 + up.at * 0.6f;
        float seen = here.soft() * Math.max(0, Math.min(1, 1 + up.at / (150 * dp)));    // swiped away, it goes out
        if (seen == 0) return;
        box.set(cx - wide / 2, y, cx + wide / 2, y + high);
        float r = Math.min(Math.min(wide, high) / 2, ROUND * dp);
        glass(c, box, r, seen, y);
        float grown = little ? 0 : smooth((high - STRIP * dp) / (70 * dp));         // the eye moves from the middle to the corner
        // As a circle, whatever its size, the eye is in its very middle, and otherwise in the middle of the round end.
        float end = Math.min(wide, little ? high : Math.min(high, STRIP * dp + swell)) / 2;
        float ex = box.left + mix(end, (PAD + 7) * dp, grown), ey = y + (little ? high / 2 : mix(Math.min(high, STRIP * dp + swell) / 2, HEAD * dp, grown));
        if (red.at < 1) eye(c, ex, ey, mix(1, 1.18f, grown), seen * (1 - red.soft()), 1 - grown);
        if (red.at > 0) Overlay.mark(c, ex, ey, 8.6f * dp * mix(1, 1.1f, grown) * mix(0.6f, 1, red.soft()), seen * red.soft(), fill);
        if (strip.at > 0) stripWords(c, seen);
        if (little && strip.at > 0 && !note.isEmpty()) {                            // how long it took, when that's to be shown: under the capsule, there's no room in it
            small.setTextSize(11 * sp);
            small.setColor(colour(255, 255, 255, 0.95f * strip.soft() * seen));
            small.setShadowLayer(3 * dp, 0, 0, colour(0, 0, 0, 0.7f * strip.soft() * seen));
            c.drawText(note, cx - small.measureText(note) / 2, box.bottom + 11 * dp - (small.descent() + small.ascent()) / 2, small);
            small.clearShadowLayer();
        }
        if (panel.at > 0) panelWords(c, y, seen);
    }

    /**
     * One even sheet of glass. The page itself is seen through it, bent at the edge, and light runs along the edge. There's no tint,
     * whatever Talkpoint is doing, and nothing behind the letters that isn't everywhere. Where no picture of the page can be had, one
     * plain colour lies over all of it instead.
     */
    private void clearGlass(Canvas c, RectF s, float r, float seen) {
        float solid = glass * seen, words = Math.max(strip.soft(), panel.soft()) * (1 - turned.soft()), got = back == null ? 0 : backdrop.soft(), plain = words * blind.soft() * Math.max(0.8f, haze());
        if (lens != null && c.isHardwareAccelerated()) {
            boolean two = backBefore != null && backBefore.lens != null && got < 1;
            if (two) lens.draw(c, s, r, dp, backBefore.lens, 1, words * haze(), 0, dark, 0, 1, solid);
            lens.draw(c, s, r, dp, back == null ? null : back.lens, got, words * haze(), plain, dark, 1, two ? 0 : 1, solid);
        } else {
            line.setShader(null);
            line.setStrokeWidth(dp);
            line.setColor(colour(0, 0, 0, 0.16f * solid));
            edge.set(s);
            edge.inset(-0.5f * dp, -0.5f * dp);
            c.drawRoundRect(edge, r + 0.5f * dp, r + 0.5f * dp, line);
            m.setScale(s.width(), s.height());
            m.postTranslate(s.left, s.top);
            bandShader.setLocalMatrix(m);
            line.setShader(bandShader);
            line.setStrokeWidth(1.2f * dp);
            line.setColor(0xFFFFFFFF);
            for (int k = 0; k < 4; k++) {
                float d = (0.6f + 1.1f * k) * dp, q = Math.max(1, r - d);
                if (s.height() < 2 * d + 2 * dp) break;
                line.setAlpha(Math.round(255 * solid * (k == 0 ? 0.95f : 0.26f / k)));
                edge.set(s);
                edge.inset(d, d);
                c.drawRoundRect(edge, q, q, line);
            }
            line.setShader(null);
        }
        if (lens == null && words > 0) {                                    // Android 12 and older has no lens, so there it's the plain colour as well
            fill.setShader(null);
            fill.setColor(dark ? colour(17, 19, 23, 0.8f * words * seen) : colour(250, 251, 253, 0.8f * words * seen));
            c.drawRoundRect(s, r, r, fill);
        }
        if (turned.at > 0) { fill.setShader(null); fill.setColor(dark ? colour(255, 255, 255, 0.95f * turned.soft() * seen) : colour(16, 19, 25, 0.95f * turned.soft() * seen)); c.drawRoundRect(s, r, r, fill); }
    }

    /** Light from the eye, a little more of it with a voice. */
    private void shine(Canvas c, RectF s, float r, float solid) {
        float strong = light * (0.75f + 0.5f * voice) * (mood == IslandPlan.Mood.THINKING ? 0.86f + 0.14f * (float) Math.sin(clock / 260.0) : 1);
        int now = colour(glowR, glowG, glowB, 1);
        if (glowShader == null || now != glowOf) { glowOf = now; glowShader = new RadialGradient(0, 0, 1, new int[] {now, now & 0xFFFFFF | 0x66000000, now & 0xFFFFFF}, new float[] {0, 0.42f, 1}, Shader.TileMode.CLAMP); }
        float reach = Math.max(s.height() * 0.95f, s.width() * 0.52f), wander = mood == IslandPlan.Mood.THINKING ? (float) Math.sin(clock / 620.0) * 0.10f * s.width() * busy.at : 0;
        m.setScale(reach, reach * 0.86f);
        m.postTranslate(s.left + Math.min(s.width() / 2, (PAD + 7) * dp) + Math.max(0, wander + 0.10f * s.width() * busy.at), s.top + Math.min(s.height() / 2, HEAD * dp));
        glowShader.setLocalMatrix(m);
        piece(c, s, r, glowShader, strong * solid);
    }

    private void glass(Canvas c, RectF s, float r, float seen, float y) {
        if (edged) { clearGlass(c, s, r, seen); return; }
        float solid = glass * seen * (s.width() < 40 * dp ? 0.86f : 1), thin = Math.max(clear, back == null ? 0 : backdrop.soft());
        // Dark hairline outside, so that it has an edge on a white page too.
        line.setShader(null);
        line.setStrokeWidth(dp);
        line.setColor(colour(0, 0, 0, (dark ? 0.17f : 0.12f) * seen * glass));
        edge.set(s);
        edge.inset(-0.5f * dp, -0.5f * dp);
        c.drawRoundRect(edge, r + 0.5f * dp, r + 0.5f * dp, line);
        if (back != null) {
            if (backBefore != null) behind(c, s, r, backBefore, seen);
            behind(c, s, r, back, seen * backdrop.soft());
        }
        // The glass itself: thinner where there's something blurred to look at.
        m.setScale(1, s.height());
        m.postTranslate(0, s.top);
        baseShader.setLocalMatrix(m);
        piece(c, s, r, baseShader, solid * mix(1, dark ? 0.77f : 0.70f, thin));
        if (strip.at > 0) { fill.setShader(null); fill.setColor(dark ? colour(26, 29, 36, 0.55f * strip.soft() * solid) : colour(255, 255, 255, 0.6f * strip.soft() * solid)); c.drawRoundRect(s, r, r, fill); }      // words need more to stand on
        if (tint > 0) { fill.setShader(null); fill.setColor(colour(glowR, glowG, glowB, tint * solid)); c.drawRoundRect(s, r, r, fill); }
        shine(c, s, r, solid);
        m.setScale(s.width(), Math.max(s.height(), s.width() * 0.42f));
        m.postTranslate(s.left, s.top);
        sheenShader.setLocalMatrix(m);
        piece(c, s, r, sheenShader, solid);
        piece(c, s, r, grainShader, seen * glass);
        if (turned.at > 0) { fill.setShader(null); fill.setColor(dark ? colour(255, 255, 255, 0.95f * turned.soft() * seen) : colour(16, 19, 25, 0.95f * turned.soft() * seen)); c.drawRoundRect(s, r, r, fill); }
        // The cut edge of the glass catches the light.
        m.setScale(1, s.height());
        m.postTranslate(0, s.top);
        rimShader.setLocalMatrix(m);
        line.setShader(rimShader);
        line.setColor(0xFFFFFFFF);
        line.setAlpha(Math.round(255 * seen * mix(0.75f, 1, glass)));
        edge.set(s);
        edge.inset(0.6f * dp, 0.6f * dp);
        c.drawRoundRect(edge, r - 0.6f * dp, r - 0.6f * dp, line);
        line.setShader(null);
    }

    private void piece(Canvas c, RectF s, float r, Shader sh, float a) {
        if (a <= 0) return;
        fill.setShader(sh);
        fill.setColor(0xFFFFFFFF);
        fill.setAlpha(Math.round(255 * Math.min(1, a)));
        c.drawRoundRect(s, r, r, fill);
        fill.setShader(null);
    }

    private void behind(Canvas c, RectF s, float r, Behind b, float a) {
        if (a <= 0) return;
        pic.setShader(b.soft);
        pic.setAlpha(Math.round(255 * a));
        c.drawRoundRect(s, r, r, pic);
    }

    /** An eye: open when it's awake, wider with a voice, looking around while it thinks, closed when it's asleep. */
    private void eye(Canvas c, float x, float y, float size, float seen, float alone) {
        float t = turned.soft(), rr = dark ? mix(inkR, 14, t) : mix(inkR, 255, t), gg = dark ? mix(inkG, 16, t) : mix(inkG, 255, t), bb = dark ? mix(inkB, 20, t) : mix(inkB, 255, t);
        float a = seen * mix(0.85f, 0.96f, open.at), b = busy.soft(), o = open.soft(), v = mood == IslandPlan.Mood.ASLEEP ? 0 : voice;
        float r = (5.4f + 2.9f * v) * dp * size;
        edge.set(x - r, y - r, x + r, y + r);
        line.setStrokeWidth((1.7f + 0.7f * v) * dp * size);
        // As a small circle it may lie on anything, so it brings a little of the opposite with it. In the open glass there's nothing around it.
        int other = edged && t < 0.5f && alone > 0.02f ? dark ? colour(0, 0, 0, 0.42f * a * alone) : colour(255, 255, 255, 0.55f * a * alone) : 0;
        if (other != 0) { line.setShadowLayer(2.4f * dp, 0, 0, other); fill.setShadowLayer(2.4f * dp, 0, 0, other); }
        float sweep = mix(mix(130, 360, o), 104, b), middle = mix(90, clock / 3.1f % 360, b);
        if (b > 0) { line.setColor(colour(rr, gg, bb, a * 0.26f * b)); c.drawCircle(x, y, r, line); }
        line.setColor(colour(rr, gg, bb, a));
        if (sweep > 359) c.drawCircle(x, y, r, line);
        else c.drawArc(edge, middle - sweep / 2, sweep, false, line);
        fill.setShader(null);
        fill.setColor(colour(rr, gg, bb, a * o * (1 - off.at)));
        c.drawCircle(x, y, (1.75f + 0.9f * v) * dp * size * mix(0.3f, 1, o), fill);
        if (off.at > 0) { float k = r * 1.05f * off.at; line.setColor(colour(rr, gg, bb, a)); c.drawLine(x - k, y + k, x + k, y - k, line); }
        if (other != 0) { line.clearShadowLayer(); fill.clearShadowLayer(); }
    }

    private void words(TextPaint p, float a) {
        float t = turned.soft(), v = dark ? mix(255, 14, t) : mix(20, 255, t);
        p.setColor(colour(v, v, dark ? v : Math.min(255, v + 4 * (1 - t)), a));
        shade(p, dark ? a * (1 - t) : 0);
    }

    /** White letters on glass with something bright behind it need a little shade around them. Dark ones have nothing around them. */
    private void shade(TextPaint p, float a) {
        if (a <= 0) p.clearShadowLayer(); else p.setShadowLayer(3.5f * dp, 0, 0.5f * dp, colour(0, 0, 0, (edged ? 0.32f : 0.5f) * a));
    }

    private void stripWords(Canvas c, float seen) {
        float a = 0.96f * strip.soft() * seen, x = box.left + (little ? box.height() / 2 + BESIDE * dp : (stripHigh - 1) * dp);
        c.save();
        c.clipRect(box);
        if (two != null) {
            words(two.getPaint(), a);
            c.translate(x, box.centerY() - two.getHeight() / 2f);
            two.draw(c);
        } else {
            small.setTextSize(letters());
            words(small, a);
            CharSequence s = TextUtils.ellipsize(stripWords, small, Math.max(0, stripWide - (stripHigh + (little ? 12 : 13)) * dp), stripEnd ? TextUtils.TruncateAt.START : TextUtils.TruncateAt.END);
            c.drawText(s, 0, s.length(), x, box.top + (little ? box.height() : Math.min(box.height(), STRIP * dp)) / 2 - (small.descent() + small.ascent()) / 2, small);
        }
        c.restore();
    }

    private void panelWords(Canvas c, float y, float seen) {
        float a = panel.soft() * seen, x = box.left + PAD * dp, width = full.width() - 2 * PAD * dp, k = swap.soft();
        lay(width);
        c.save();
        c.clipRect(box);
        small.setTextSize(13.5f * sp);
        small.setColor(colour(inkR, inkG, inkB, 0.96f * a));
        shade(small, dark ? a : 0);
        float ly = y + HEAD * dp - (small.descent() + small.ascent()) / 2;
        c.drawText(label, 0, label.length(), x + 25 * dp, ly, small);
        if (!note.isEmpty()) {
            small.setTextSize(11 * sp);
            words(small, (edged ? 0.7f : 0.5f) * a);
            small.setTextAlign(Paint.Align.RIGHT);
            CharSequence n = TextUtils.ellipsize(note, small, width * 0.6f, TextUtils.TruncateAt.END);
            c.drawText(n, 0, n.length(), box.right - PAD * dp, ly, small);
            small.setTextAlign(Paint.Align.LEFT);
        }
        // What was said is big until there's an answer. Then it makes room for that.
        if (k < 1 && saidBig != null) {
            words(saidBig.getPaint(), 0.97f * a * (1 - smooth(k * 1.8f)));
            c.save();
            c.translate(x, y + WORDS_AT * dp - 5 * dp * k);
            saidBig.draw(c);
            c.restore();
        }
        if (k > 0) {
            float late = smooth((k - 0.25f) / 0.75f);
            small.setTextSize(15.5f * sp);
            words(small, (edged ? 0.9f : 0.76f) * a * late);
            if (saidSmall.length() > 0) c.drawText(saidSmall, 0, saidSmall.length(), x, y + (WORDS_AT + 13) * dp, small);
            if (answerBig != null) {
                words(answerBig.getPaint(), 0.97f * a * late);
                c.translate(x, y + answerAt() * dp + 9 * dp * (1 - late));
                answerBig.draw(c);
            }
        }
        c.restore();
    }

    private float answerAt() { return saidSmall.length() > 0 ? WORDS_AT + 27 : WORDS_AT; }

    private static final float[] SIZES = {32, 28.5f, 25, 22, 19, 17};

    private void lay(float width) {
        if (saidBig == null && !said.isEmpty()) {
            saidBig = fit(said, width, full.height() - (WORDS_AT + 16) * dp, true);
            small.setTextSize(15.5f * sp);
            saidSmall = TextUtils.ellipsize(said, small, width, TextUtils.TruncateAt.END);
        }
        if (said.isEmpty()) saidSmall = "";
        if (answerBig == null && !answer.isEmpty()) answerBig = fit(answer, width, full.height() - (answerAt() + 16) * dp, false);
    }

    /** The biggest letters that fit. Of something too long, the end is what counts while it's being said, and the beginning otherwise. */
    private StaticLayout fit(String s, float width, float height, boolean end) {
        StaticLayout l = null;
        for (float size : SIZES) {
            l = layout(s, size, width, 99);
            if (l.getHeight() <= height) return l;
        }
        int lines = 1;
        while (lines < l.getLineCount() && l.getLineBottom(lines) <= height) lines++;
        if (!end) return layout(s, SIZES[SIZES.length - 1], width, lines);
        int from = l.getLineStart(Math.max(0, l.getLineCount() - lines));
        return layout("…" + s.substring(Math.min(s.length(), from + 2)).trim(), SIZES[SIZES.length - 1], width, lines);
    }

    private StaticLayout layout(String s, float size, float width, int lines) {
        TextPaint p = new TextPaint(big);
        p.setTextSize(size * sp);
        return StaticLayout.Builder.obtain(s, 0, s.length(), p, Math.max(1, Math.round(width))).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0, 1.04f).setIncludePad(false)
                .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).build();
    }
}
