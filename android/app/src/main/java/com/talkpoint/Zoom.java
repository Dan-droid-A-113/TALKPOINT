package com.talkpoint;

/**
 * Two fingers that spread apart or come together, as Android's own zooming expects them. It only starts to zoom once they're about
 * 27 mm apart, and the edges of the screen belong to the back gesture. Plain Java, so it can be tested on a computer. [feature: zoom]
 */
final class Zoom {

    private Zoom() {}

    /** The fingers lie on a slanted line, so that they're never taken for a scroll. */
    private static final double ANGLE = Math.toRadians(62);
    static final float ONCE = 2f;

    static final class Pinch {
        final float[] a, b;                  // one finger and the other: from x, y to x, y
        final float by;                      // so many times bigger, below 1 smaller
        final long ms;
        Pinch(float[] a, float[] b, float by, long ms) { this.a = a; this.b = b; this.by = by; this.ms = ms; }
    }

    /**
     * l, t, r, b: where fingers may be. least: how far apart they have to be before anything zooms. x, y: what's to be zoomed in on, which
     * ends up in the middle. by: how much bigger, or below 1 smaller.
     */
    static Pinch pinch(float l, float t, float r, float b, float least, float x, float y, float by) {
        double cos = Math.cos(ANGLE), sin = Math.sin(ANGLE);
        boolean in = by >= 1;
        float want = in ? by : 1 / by, mx = (l + r) / 2, my = (t + b) / 2;
        double most = Math.min((r - l) / cos, (b - t) / sin), near = Math.min(least * 1.08, most / 1.25), far = Math.min(most, near * want);
        // Zooming in begins around what's wanted, as near to it as two fingers can get, and ends in the middle of the page.
        float sx = in ? between(x, l + (float) (near / 2 * cos), r - (float) (near / 2 * cos)) : mx, sy = in ? between(y, t + (float) (near / 2 * sin), b - (float) (near / 2 * sin)) : my;
        double from = in ? near : far, to = in ? far : near;
        float[] one = {(float) (sx + from / 2 * cos), (float) (sy - from / 2 * sin), (float) (mx + to / 2 * cos), (float) (my - to / 2 * sin)};
        float[] two = {(float) (sx - from / 2 * cos), (float) (sy + from / 2 * sin), (float) (mx - to / 2 * cos), (float) (my + to / 2 * sin)};
        return new Pinch(one, two, (float) (to / from), Math.round(260 + 170 * Math.min(1, far / near - 1)));
    }

    private static float between(float v, float a, float b) { return a > b ? (a + b) / 2 : Math.max(a, Math.min(b, v)); }

    /** How much altogether, and in how many goes. much: bit, lot, all or "". */
    static float[] goes(String way, String much, int times) {
        float by = much.equals("bit") ? 1.4f : much.equals("lot") ? 2.2f : much.equals("all") ? 2.4f : ONCE;
        int n = much.equals("all") ? 5 : much.equals("lot") ? 2 : Math.max(1, Math.min(6, times));
        if (way.equals("reset")) { by = 2.4f; n = 4; }
        float[] out = new float[n];
        java.util.Arrays.fill(out, way.equals("in") ? by : 1 / by);
        return out;
    }
}
