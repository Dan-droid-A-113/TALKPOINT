package com.talkpoint;

/**
 * Turns a piece of a screenshot into what you'd see of it through glass. For the haze, which is all there is when it's frosted: a tiny,
 * soft picture in which nothing can be read any more. Drawn large again it looks blurred. Plain Java. [feature: glass island]
 */
final class FrostMath {

    private static final int REACH = 2;

    private FrostMath() {}

    /** px is w by h, opaque. The answer is cols by rows. */
    static int[] soften(int[] px, int w, int h, int cols, int rows) { return soften(px, w, h, cols, rows, 3); }

    /** rounds: how soft. 3 for frosted glass, 2 behind the words on clear glass. */
    static int[] soften(int[] px, int w, int h, int cols, int rows, int rounds) {
        float[][] c = new float[3][cols * rows];
        for (int y = 0; y < rows; y++) {
            int y0 = y * h / rows, y1 = Math.max(y0 + 1, (y + 1) * h / rows);
            for (int x = 0; x < cols; x++) {
                int x0 = x * w / cols, x1 = Math.max(x0 + 1, (x + 1) * w / cols), r = 0, g = 0, b = 0, n = 0;
                for (int j = y0; j < y1; j += 2) for (int i = x0; i < x1; i += 2) { int p = px[j * w + i]; r += p >> 16 & 255; g += p >> 8 & 255; b += p & 255; n++; }
                int k = y * cols + x;
                c[0][k] = r / (float) n; c[1][k] = g / (float) n; c[2][k] = b / (float) n;
            }
        }
        float[] t = new float[cols * rows];
        for (float[] a : c) for (int i = 0; i < rounds; i++) { pass(a, t, cols, rows, 1, cols); pass(t, a, rows, cols, cols, 1); }
        int[] out = new int[cols * rows];
        for (int i = 0; i < out.length; i++) {
            float r = c[0][i], g = c[1][i], b = c[2][i], grey = 0.3f * r + 0.59f * g + 0.11f * b;      // blurring washes colours out, so they get some back
            out[i] = 0xFF000000 | full(r, grey) << 16 | full(g, grey) << 8 | full(b, grey);
        }
        return out;
    }

    /**
     * The page with its writing taken out: words and lines on it fade away instead of turning into a grey smear, because what's like its
     * background counts more: under dark letters whatever is bright, and under white ones whatever is dark.
     */
    static int[] ground(int[] px, int w, int h, int cols, int rows, boolean night) {
        float[] weight = night ? DARK_COUNTS : BRIGHT_COUNTS;
        float[][] c = new float[4][cols * rows];
        for (int y = 0; y < rows; y++) {
            int y0 = y * h / rows, y1 = Math.max(y0 + 1, (y + 1) * h / rows);
            for (int x = 0; x < cols; x++) {
                int x0 = x * w / cols, x1 = Math.max(x0 + 1, (x + 1) * w / cols), n = 0;
                float r = 0, g = 0, b = 0, all = 0;
                for (int j = y0; j < y1; j += 2) for (int i = x0; i < x1; i += 2) {
                    int p = px[j * w + i], R = p >> 16 & 255, G = p >> 8 & 255, B = p & 255;
                    float k = weight[77 * R + 150 * G + 29 * B >> 8];
                    r += R * k; g += G * k; b += B * k; all += k; n++;
                }
                int k = y * cols + x;
                c[0][k] = r / n; c[1][k] = g / n; c[2][k] = b / n; c[3][k] = all / n;
            }
        }
        float[] t = new float[cols * rows];
        for (float[] a : c) for (int i = 0; i < 2; i++) { pass(a, t, cols, rows, 1, cols); pass(t, a, rows, cols, cols, 1); }
        int[] out = new int[cols * rows];
        for (int i = 0; i < out.length; i++) { float k = 1 / c[3][i]; out[i] = 0xFF000000 | Math.min(255, Math.round(c[0][i] * k)) << 16 | Math.min(255, Math.round(c[1][i] * k)) << 8 | Math.min(255, Math.round(c[2][i] * k)); }
        return out;
    }

    private static final float[] BRIGHT_COUNTS = new float[256], DARK_COUNTS = new float[256];
    static { for (int i = 0; i < 256; i++) { BRIGHT_COUNTS[i] = (float) Math.pow(i / 255.0, 2) + 0.004f; DARK_COUNTS[i] = (float) Math.pow(1 - i / 255.0, 2) + 0.004f; } }

    /** The same, softer still: this is the haze that lies over the whole glass when it isn't quite clear. Nothing in it has an edge. */
    static int[] haze(int[] ground, int cols, int rows) {
        float[][] c = new float[3][cols * rows];
        for (int i = 0; i < ground.length; i++) { c[0][i] = ground[i] >> 16 & 255; c[1][i] = ground[i] >> 8 & 255; c[2][i] = ground[i] & 255; }
        float[] t = new float[cols * rows];
        for (float[] a : c) for (int i = 0; i < 3; i++) { pass(a, t, cols, rows, 1, cols); pass(t, a, rows, cols, cols, 1); }
        int[] out = new int[ground.length];
        for (int i = 0; i < out.length; i++) out[i] = 0xFF000000 | Math.round(c[0][i]) << 16 | Math.round(c[1][i]) << 8 | Math.round(c[2][i]);
        return out;
    }

    /** A small picture of it, each dot the middle of what was there. */
    static int[] small(int[] px, int w, int h, int cols, int rows) { return soften(px, w, h, cols, rows, 0); }

    /** How bright that is, 0 to 255: half of it is brighter. */
    static int light(int[] p) {
        int[] g = new int[p.length];
        for (int i = 0; i < p.length; i++) g[i] = grey(p[i]);
        java.util.Arrays.sort(g);
        return g.length == 0 ? 0 : g[g.length / 2];
    }

    /** Whether glass is clearer with white words on a page this bright. In between, the phone's own theme decides. */
    static boolean night(int light, boolean phone) { return light < (phone ? 128 : 104); }

    /**
     * Whether white words are easier to read than dark ones on this page with pale (0 to 1) of its haze over it: where they stand, large
     * letters should stand out at least 3 to 1 at as many spots as possible. When there's hardly a difference, guess counts, so that the
     * colour doesn't change from one page to the next without need.
     */
    static boolean white(int[] px, int w, int h, int[] forDark, int[] forWhite, int cols, int rows, float pale, boolean guess) {
        return white(px, w, h, w / 20, h / 12, w * 4 / 5, h * 4 / 5, forDark, forWhite, cols, rows, pale, 3, guess);
    }

    /** The words are within l, t, r and b. least: how much they have to stand out. Small letters need more than large ones. */
    static boolean white(int[] px, int w, int h, int l, int t, int r, int b, int[] forDark, int[] forWhite, int cols, int rows, float pale, float least, boolean guess) {
        int dark = 0, white = 0, all = 0;
        final float bright = least * (0.007f + 0.05f) - 0.05f, dim = 1.05f / least - 0.05f;
        for (int y = t; y < b; y += 5) for (int x = l; x < r; x += 5) {
            int p = px[y * w + x], k = Math.min(rows - 1, y * rows / h) * cols + Math.min(cols - 1, x * cols / w);
            all++;
            if (shines(p, forDark[k], pale) >= bright) dark++;
            if (shines(p, forWhite[k], pale) <= dim) white++;
        }
        return Math.abs(white - dark) < all * 0.04f ? guess : white > dark;
    }

    /** How much light comes from a spot of the page with that much haze over it, 0 to 1. */
    private static float shines(int p, int haze, float pale) {
        float r = (p >> 16 & 255) * (1 - pale) + (haze >> 16 & 255) * pale, g = (p >> 8 & 255) * (1 - pale) + (haze >> 8 & 255) * pale, b = (p & 255) * (1 - pale) + (haze & 255) * pale;
        return 0.2126f * LIGHT[Math.round(r)] + 0.7152f * LIGHT[Math.round(g)] + 0.0722f * LIGHT[Math.round(b)];
    }

    private static final float[] LIGHT = new float[256];
    static { for (int i = 0; i < 256; i++) { double v = i / 255.0; LIGHT[i] = (float) (v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4)); } }

    /** As bright as it looks: a strong green is much brighter than a strong blue. */
    private static int grey(int p) { int r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255; return (int) Math.round(Math.sqrt(0.2126 * r * r + 0.7152 * g * g + 0.0722 * b * b)); }

    /** As bright as the haze may be under white words, and as dark as it may be under dark ones, 0 to 255. With half of the page shining through, large letters then stand out 3 to 1 nearly everywhere. */
    static final int NIGHT_MOST = 80, DAY_LEAST = 175;

    /**
     * The same picture without a tint: only the places on which the words couldn't be read are changed, and only as far as it takes.
     * On many pages that's nothing at all. For clear glass.
     */
    static int[] readable(int[] p, boolean night) {
        int[] out = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            int r = p[i] >> 16 & 255, g = p[i] >> 8 & 255, b = p[i] & 255;
            float is = grey(p[i]), to = night ? calm(is, NIGHT_MOST) : 255 - calm(255 - is, 255 - DAY_LEAST);
            if (Math.abs(to - is) < 0.5f) { out[i] = p[i] | 0xFF000000; continue; }
            // Darker by the same share for each colour, or lighter by a little white in it, so that a colour stays what it is. In light, not in numbers.
            float k = night ? to / is : (to * to - is * is) / (255f * 255f - is * is);
            out[i] = 0xFF000000 | (night ? part(r, k) << 16 | part(g, k) << 8 | part(b, k) : white(r, k) << 16 | white(g, k) << 8 | white(b, k));
        }
        return out;
    }

    /** Nearly all the way up nothing changes. What's more is squeezed into the rest, so that there's no line where it begins. */
    static float calm(float v, float most) {
        float from = most * 0.78f, room = most - from;
        return v <= from ? v : from + room * (1 - (float) Math.exp(-(v - from) / room));
    }

    private static int part(int v, float k) { return Math.max(0, Math.min(255, (int) (v * k))); }
    private static int white(int v, float k) { return Math.max(0, Math.min(255, (int) Math.ceil(Math.sqrt(v * v + (255f * 255f - v * v) * k)))); }

    /** The page as it lies behind clear glass, nearly sharp: half as wide and high as it was, and each dot mixed a little with its neighbours. */
    static int[] near(int[] px, int w, int h, int cols, int rows) {
        int[] a = new int[cols * rows], t = new int[cols * rows];
        for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) {
            int i = Math.min(h - 1, 2 * y) * w + Math.min(w - 1, 2 * x), right = 2 * x + 1 < w ? 1 : 0, down = 2 * y + 1 < h ? w : 0;
            int p = px[i], q = px[i + right], r = px[i + down], s = px[i + right + down];
            // Two colours at a time: red and blue have room between them.
            int rb = (p & 0xFF00FF) + (q & 0xFF00FF) + (r & 0xFF00FF) + (s & 0xFF00FF), g = (p & 0xFF00) + (q & 0xFF00) + (r & 0xFF00) + (s & 0xFF00);
            a[y * cols + x] = rb >> 2 & 0xFF00FF | g >> 2 & 0xFF00;
        }
        for (int round = 0; round < 2; round++) { mild(a, t, cols, rows, 1, cols); mild(t, a, rows, cols, cols, 1); }
        for (int i = 0; i < a.length; i++) a[i] |= 0xFF000000;
        return a;
    }

    /** One, two, three, two, one: a dot and two on each side of it. */
    private static void mild(int[] from, int[] to, int n, int lines, int step, int line) {
        for (int l = 0; l < lines; l++) {
            int at = l * line;
            for (int i = 0; i < n; i++) {
                int p = from[at + Math.max(0, i - 2) * step], q = from[at + Math.max(0, i - 1) * step], r = from[at + i * step], s = from[at + Math.min(n - 1, i + 1) * step], t = from[at + Math.min(n - 1, i + 2) * step];
                int red = (p >> 16 & 255) + (t >> 16 & 255) + 2 * ((q >> 16 & 255) + (s >> 16 & 255)) + 3 * (r >> 16 & 255);
                int green = (p >> 8 & 255) + (t >> 8 & 255) + 2 * ((q >> 8 & 255) + (s >> 8 & 255)) + 3 * (r >> 8 & 255);
                int blue = (p & 255) + (t & 255) + 2 * ((q & 255) + (s & 255)) + 3 * (r & 255);
                to[at + i * step] = red / 9 << 16 | green / 9 << 8 | blue / 9;
            }
        }
    }

    private static int full(float v, float grey) { return Math.max(0, Math.min(255, Math.round(grey + (v - grey) * 1.22f))); }

    /** Whether anything in the picture is see-through. On the home screen that's where the wallpaper is: it belongs to no app, so it's in no app's picture. */
    static boolean holes(int[] px) {
        for (int i = 0; i < px.length; i += 7) if (px[i] >>> 24 < 250) return true;
        return false;
    }

    /** How much there is at each dot of the nearly sharp picture, 0 to 255. Asked before the holes are filled. */
    static int[] there(int[] px, int w, int h, int cols, int rows) {
        int[] a = new int[cols * rows];
        for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) a[y * cols + x] = px[Math.min(h - 1, 2 * y) * w + Math.min(w - 1, 2 * x)] >>> 24;
        return a;
    }

    /** Fills them with one colour, the wallpaper's own. */
    static void fill(int[] px, int wall) {
        int r = wall >> 16 & 255, g = wall >> 8 & 255, b = wall & 255;
        for (int i = 0; i < px.length; i++) {
            int a = px[i] >>> 24;
            if (a == 255) continue;
            int p = px[i], no = 255 - a;
            px[i] = 0xFF000000 | ((p >> 16 & 255) * a + r * no) / 255 << 16 | ((p >> 8 & 255) * a + g * no) / 255 << 8 | ((p & 255) * a + b * no) / 255;
        }
    }

    /** Averages each spot with its neighbours along one direction. step: from one to the next, line: from one line to the next. */
    private static void pass(float[] from, float[] to, int n, int lines, int step, int line) {
        for (int l = 0; l < lines; l++) for (int i = 0; i < n; i++) {
            float s = 0;
            for (int k = -REACH; k <= REACH; k++) s += from[l * line + Math.max(0, Math.min(n - 1, i + k)) * step];
            to[l * line + i * step] = s / (2 * REACH + 1);
        }
    }
}
