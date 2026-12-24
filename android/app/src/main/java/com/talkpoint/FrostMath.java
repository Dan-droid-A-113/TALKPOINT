package com.talkpoint;

/**
 * Turns a piece of a screenshot into what you'd see of it through frosted glass: a tiny, soft picture in which nothing can
 * be read any more. Drawn large again it looks blurred. Plain Java. [feature: glass island]
 */
final class FrostMath {

    private static final int REACH = 2, ROUNDS = 3;

    private FrostMath() {}

    /** px is w by h, opaque. The answer is cols by rows. */
    static int[] soften(int[] px, int w, int h, int cols, int rows) {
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
        for (float[] a : c) for (int i = 0; i < ROUNDS; i++) { pass(a, t, cols, rows, 1, cols); pass(t, a, rows, cols, cols, 1); }
        int[] out = new int[cols * rows];
        for (int i = 0; i < out.length; i++) {
            float r = c[0][i], g = c[1][i], b = c[2][i], grey = 0.3f * r + 0.59f * g + 0.11f * b;      // blurring washes colours out, so they get some back
            out[i] = 0xFF000000 | full(r, grey) << 16 | full(g, grey) << 8 | full(b, grey);
        }
        return out;
    }

    private static int full(float v, float grey) { return Math.max(0, Math.min(255, Math.round(grey + (v - grey) * 1.22f))); }

    /** Averages each spot with its neighbours along one direction. step: from one to the next, line: from one line to the next. */
    private static void pass(float[] from, float[] to, int n, int lines, int step, int line) {
        for (int l = 0; l < lines; l++) for (int i = 0; i < n; i++) {
            float s = 0;
            for (int k = -REACH; k <= REACH; k++) s += from[l * line + Math.max(0, Math.min(n - 1, i + k)) * step];
            to[l * line + i * step] = s / (2 * REACH + 1);
        }
    }
}
