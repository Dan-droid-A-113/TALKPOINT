package com.talkpoint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds the pictures on a picture of the screen: the photos in a gallery, a big one in an article, one in a chat. Also round and
 * square buttons. It's for pages where Android doesn't say what's there.
 *
 * It goes by how pages are made. Between two photos there's a thin line of the page's own colour, and that colour is exactly the
 * same everywhere, which hardly anything in a photo is. So the page is cut along such lines, across and then down, until nothing
 * can be cut any more. What's left and is full of colours is a picture. Photos in a gallery stand in rows and columns, so a dark
 * one on a dark page, whose edges can't be seen, is where the others say that it has to be.
 *
 * It gets a small copy, about one dot for each "dp" of the screen (some 360 across), and looks at every dot only a few times.
 *
 * [feature: look at the screen] Plain Java, so it can be tested on a computer.
 */
final class PictureFinder {

    enum Kind { PICTURE, ROUND, BUTTON }

    /** Where something is, in dots of the small copy. grid: one of many of the same size, in rows and columns. */
    static final class Found {
        final Kind kind;
        final int l, t, r, b;
        final boolean grid;
        Found(Kind k, int l, int t, int r, int b, boolean g) { kind = k; this.l = l; this.t = t; this.r = r; this.b = b; grid = g; }
        @Override public String toString() { return kind + " " + l + "," + t + "-" + r + "," + b + (grid ? " in a grid" : ""); }
    }

    /** Part of the page that can't be cut any further, and what it looks like. */
    private static final class Leaf {
        final int l, t, r, b;
        double page;                    // how much of it has the page's own colour
        double most;                    // how much of it has its most common colour, or nearly that one
        double flat;                    // how much of it has one colour exactly, as only something drawn has
        int colours, edge, around;      // edge: the colour that goes all around the inside of it, or 0. around: the one it was cut out of
        boolean round, used, alike;             // alike: as big as other pictures and right under them
        final List<Leaf> in = new ArrayList<>();          // what's in it, when it's a card or a speech bubble
        Leaf(int l, int t, int r, int b) { this.l = l; this.t = t; this.r = r; this.b = b; }
        int w() { return r - l; }
        int h() { return b - t; }
        long area() { return w() * (long) h(); }
        /** Full of colours, or dark but not all of it the same, unlike a button, a speech bubble or a line of text. */
        boolean picture() { return page <= (round ? 0.36 : 0.30) && (most <= 0.62 && colours >= 5 || flat <= 0.4); }
        /** Filled, but perhaps with one colour only: a dark photo, or a white page that someone photographed. */
        boolean solid() { return page <= 0.45; }
        /** A card or a speech bubble with a picture on it, not a picture itself. */
        boolean card() { for (Leaf x : in) if (x.picture() && x.area() >= 0.3 * area()) return true; return false; }
    }

    private static final int SAME = 0, NEAR = 15;             // how far two dots may be apart in red, green or blue to count as one colour. What's drawn is exactly the same

    private final int[] px;
    private final int w, h;
    private final float u;                                    // dots for one dp
    private final List<Leaf> leaves = new ArrayList<>();
    private final int[] bins = new int[4096];
    private int page;                                         // the colour that most of the page has between its things

    private PictureFinder(int[] px, int w, int h, float u) { this.px = px; this.w = w; this.h = h; this.u = u; }

    /** Everything it finds, from the top down and from left to right. dot: how many dots of this copy one dp of the screen has. */
    static List<Found> find(int[] px, int w, int h, float dot) {
        PictureFinder f = new PictureFinder(px, w, h, dot <= 0 ? w / 360f : dot);
        f.cutPage();
        List<Found> out = f.pictures();
        f.buttons(out);
        List<Found> rows = new ArrayList<>(out);
        rows.sort((a, b) -> Integer.compare(a.t, b.t));
        List<Found> sorted = new ArrayList<>();
        while (!rows.isEmpty()) {                              // what begins above the middle of the first one stands in the same row
            Found first = rows.get(0);
            List<Found> row = new ArrayList<>();
            for (Found x : rows) if (x.t < (first.t + first.b) / 2 && x.t < first.t + Math.max(first.b - first.t, 1) / 2 + 1) row.add(x);
            rows.removeAll(row);
            row.sort((a, b) -> Integer.compare(a.l, b.l));
            sorted.addAll(row);
        }
        return sorted;
    }

    // ------------------------------------------------------------------ colours

    private static boolean like(int a, int b, int by) {
        int d = (a >> 16 & 255) - (b >> 16 & 255);
        if (d > by || d < -by) return false;
        d = (a >> 8 & 255) - (b >> 8 & 255);
        if (d > by || d < -by) return false;
        d = (a & 255) - (b & 255);
        return d <= by && d >= -by;
    }

    /** This line across, from l to r, has only the page's colour, apart from a few dots. */
    private boolean across(int y, int l, int r, int c, int also, int by) {
        int left = Math.max(1, (r - l) * 3 / 100);
        for (int i = y * w + l, e = y * w + r; i < e; i++) if (!like(px[i], c, by) && !like(px[i], also, by) && --left < 0) return false;
        return true;
    }

    private boolean down(int x, int t, int b, int c, int also, int by) {
        int left = Math.max(1, (b - t) * 3 / 100);
        for (int i = t * w + x, e = b * w + x; i < e; i += w) if (!like(px[i], c, by) && !like(px[i], also, by) && --left < 0) return false;
        return true;
    }

    // ------------------------------------------------------------------ cutting

    private int dp(float n) { return Math.max(1, Math.round(n * u)); }

    /** First along the lines that go all the way across. The page's colour may be another one at the top or the bottom. */
    private void cutPage() {
        int[] colour = new int[h];
        boolean[] line = new boolean[h];
        int[] at = {w / 90, w / 6, w / 3, w / 2, w * 2 / 3, w * 5 / 6, w - 1 - w / 90};
        for (int y = 0; y < h; y++) {
            int c = 0, best = 0;
            for (int i = 0; i < at.length && best < 4; i++) {
                int a = px[y * w + at[i]], n = 0;
                for (int j : at) if (like(px[y * w + j], a, SAME)) n++;
                if (n > best) { best = n; c = a; }
            }
            if (best < 4) continue;
            line[y] = across(y, 0, w, c, c, SAME);
            colour[y] = c;
        }
        // The page has a colour that comes back exactly. A smooth sky in a photo changes a little from line to line.
        int[] times = new int[h];
        int top = 0;
        for (int y = 0; y < h; y++) {
            if (!line[y]) continue;
            for (int z = 0; z < h; z++) if (line[z] && like(colour[y], colour[z], 1)) times[y]++;
            if (times[y] > top) { top = times[y]; page = colour[y]; }
        }
        for (int y = 0; y < h; y++) if (line[y] && times[y] < 3) line[y] = false;
        if (top == 0) page = common(0, 0, w, h);
        for (int y = 0; y < h; ) {
            if (line[y]) { y++; continue; }
            int e = y;
            while (e < h && !line[e]) e++;
            if (e - y >= dp(20)) {
                int c = y > 0 ? colour[y - 1] : e < h ? colour[e] : page, d = e < h ? colour[e] : c;
                List<Leaf> one = new ArrayList<>(), two = new ArrayList<>();
                cut(0, y, w, e, c, c, SAME, 0, one);
                // A bar in another colour ends right here, so what's below counts.
                if (!like(c, d, SAME) && one.size() == 1 && one.get(0).w() > 0.9 * w) cut(0, y, w, e, d, d, SAME, 0, two);
                leaves.addAll(two.isEmpty() ? one : two);
            }
            y = e;
        }
    }

    /** The most common colour in an area. */
    private int common(int l, int t, int r, int b) {
        Arrays.fill(bins, 0);
        int sx = Math.max(1, (r - l) / 60), sy = Math.max(1, (b - t) / 60), best = 0, c = 0;
        for (int y = t; y < b; y += sy) for (int x = l; x < r; x += sx) { int p = px[y * w + x], k = (p >> 12 & 0xF00) | (p >> 8 & 0xF0) | (p >> 4 & 0xF); if (++bins[k] > best) { best = bins[k]; c = p; } }
        return c;
    }

    /** Cuts an area along lines of the page's colour, across and down, until nothing can be cut any more. */
    private void cut(int l, int t, int r, int b, int c, int also, int by, int deep, List<Leaf> to) {
        while (t < b && across(t, l, r, c, also, by)) t++;
        while (b > t && across(b - 1, l, r, c, also, by)) b--;
        if (b - t < dp(20)) return;                            // a line of text
        while (l < r && down(l, t, b, c, also, by)) l++;
        while (r > l && down(r - 1, t, b, c, also, by)) r--;
        if (r - l < dp(20)) return;
        if (deep < 12) {
            boolean some = false;
            for (int y = t, from = t; y <= b; y++) {
                if (y < b && !across(y, l, r, c, also, by)) continue;
                if (y == b && !some) break;
                some = true;
                if (y - from >= dp(20)) cut(l, from, r, y, c, also, by, deep + 1, to);
                from = y + 1;
            }
            if (some) return;
            for (int x = l, from = l; x <= r; x++) {
                if (x < r && !down(x, t, b, c, also, by)) continue;
                if (x == r && !some) break;
                some = true;
                if (x - from >= dp(20)) cut(from, t, x, b, c, also, by, deep + 1, to);
                from = x + 1;
            }
            if (some) return;
        }
        leaf(l, t, r, b, c, also, by, deep, to);
    }

    /** Nothing to cut here in that colour. It's a picture, or something that has more in it. */
    private void leaf(int l, int t, int r, int b, int c, int also, int by, int deep, List<Leaf> to) {
        Leaf f = new Leaf(l, t, r, b);
        f.around = c;
        look(f, c, by);
        if (deep < 12 && f.w() >= dp(44) && f.h() >= dp(44)) {
            f.edge = edge(l, t, r, b);
            if (f.edge != 0 && !like(f.edge, c, 1) && !like(f.edge, also, 1)) cut(l, t, r, b, f.edge, c, SAME, deep + 1, f.in);         // a card
            else if (f.w() >= dp(80) && f.h() >= dp(80)) {
                // The page may have another colour here than above, such as below a bar at the top. It shows in the lines between the things.
                int o = line(l, t, r, b, c, also);
                List<Leaf> parts = new ArrayList<>();
                if (o != 0) cut(l, t, r, b, o, o, SAME, deep + 1, parts);
                if (enough(parts, f)) { to.addAll(parts); return; }
                // Or it has a pattern, as in a chat: once more, and not so exactly, with each colour that's drawn there.
                if (by == SAME) for (int p : drawn(f)) {
                    parts.clear();
                    cut(l, t, r, b, p, p, NEAR, deep + 1, parts);
                    boolean bubble = false;                    // a photo with a smooth sky comes apart in this way too, but not into things with one colour all around
                    for (Leaf x : parts) if (x.edge != 0) bubble = true;
                    if (bubble && enough(parts, f)) { to.addAll(parts); return; }
                }
            }
        }
        to.add(f);
    }

    /** What was cut out of it is really what's in it, and not only a light in a dark photo. */
    private boolean enough(List<Leaf> parts, Leaf of) {
        long all = 0;
        for (Leaf x : parts) all += x.area();
        return !parts.isEmpty() && (all > 0.3 * of.area() || parts.size() > 1 && of.w() > 0.9 * w && of.area() > 0.3 * w * h);
    }

    /** The colours that a good part of an area has exactly, the most common one first. Photos have none. */
    private List<Integer> drawn(Leaf f) {
        java.util.HashMap<Integer, Integer> n = new java.util.HashMap<>();
        int all = 0;
        for (int y = f.t; y < f.b; y += Math.max(1, f.h() / 30)) for (int x = f.l; x < f.r; x += Math.max(1, f.w() / 30)) { all++; n.merge(px[y * w + x], 1, Integer::sum); }
        List<Integer> out = new ArrayList<>();
        for (int k : n.keySet()) if (n.get(k) >= 0.08 * all) out.add(k);
        out.sort((a, b) -> n.get(b) - n.get(a));
        return out.size() > 4 ? out.subList(0, 4) : out;
    }

    /** The colour of the lines that go all the way through an area and aren't in the page's colour, or 0. The most common one, if there are several. */
    private int line(int l, int t, int r, int b, int c, int also) {
        int best = 0, times = 0;
        int[] seen = new int[8], n = new int[8];
        for (int i = l + 1; i < r - 1 + b - t - 2; i++) {
            boolean col = i < r - 1;
            int x = col ? i : (l + r) / 2, y = col ? (t + b) / 2 : t + 1 + i - (r - 1), p = px[y * w + x];
            if (like(p, c, SAME) || like(p, also, SAME) || !(col ? down(x, t, b, p, p, 0) : across(y, l, r, p, p, 0))) continue;
            for (int k = 0; k < 8; k++) if (n[k] == 0 || seen[k] == p) { seen[k] = p; if (++n[k] > times) { times = n[k]; best = p; } break; }
        }
        return times < 2 ? 0 : best | 0xFF000000;
    }

    /** The colour all around the inside of its edges, or 0 when it has none. */
    private int edge(int l, int t, int r, int b) {
        int in = dp(1.5f), n = 0, same = 0, c = px[(t + in) * w + (l + r) / 2];
        int cx = Math.max(dp(8), (r - l) / 8), cy = Math.max(dp(8), (b - t) / 8);          // without the corners, which may be round
        for (int x = l + cx; x < r - cx; x += 2) { n += 2; if (like(px[(t + in) * w + x], c, 0)) same++; if (like(px[(b - 1 - in) * w + x], c, 0)) same++; }
        for (int y = t + cy; y < b - cy; y += 2) { n += 2; if (like(px[y * w + l + in], c, 0)) same++; if (like(px[y * w + r - 1 - in], c, 0)) same++; }
        return n > 0 && same >= 0.93 * n ? c | 0xFF000000 : 0;
    }

    /** What an area looks like, from some 2500 of its dots. */
    private void look(Leaf f, int c, int by) {
        Arrays.fill(bins, 0);
        int sx = Math.max(1, f.w() / 50), sy = Math.max(1, f.h() / 50), n = 0, bg = 0, corner = 0, corners = 0;
        int one = 0, votes = 0, ones = 0, top = 0;
        double rx = f.w() / 2.0, ry = f.h() / 2.0, mx = f.l + rx, my = f.t + ry;
        for (int y = f.t; y < f.b; y += sy) for (int x = f.l; x < f.r; x += sx) {
            int p = px[y * w + x];
            n++;
            boolean is = like(p, c, by);
            if (is) bg++;
            if (p == one) votes++; else if (--votes < 0) { one = p; votes = 1; }        // whichever has the majority is left over
            double dx = (x + 0.5 - mx) / rx, dy = (y + 0.5 - my) / ry;
            if (dx * dx + dy * dy > 1.1) { corners++; if (is) corner++; }
            int k = (p >> 12 & 0xF00) | (p >> 8 & 0xF0) | (p >> 4 & 0xF);
            if (++bins[k] > top) top = bins[k];
        }
        for (int k : bins) if (k * 250 > n) f.colours++;
        for (int y = f.t; y < f.b; y += sy) for (int x = f.l; x < f.r; x += sx) if (px[y * w + x] == one) ones++;
        f.flat = (double) ones / n;
        f.page = (double) bg / n;
        f.most = (double) top / n;
        f.round = corners > 0 && corner > 0.8 * corners && f.w() < 1.25 * f.h() && f.h() < 1.25 * f.w();
    }

    // ------------------------------------------------------------------ rows and columns

    /** Columns of the same width with the same gap between them. */
    private static final class Lattice {
        int wide, n, high, gap;
        float x, pitch;                                       // from one column to the next, which is hardly ever a whole number of dots
        boolean even;                                         // most of them have the same height
        int left(int k) { return Math.round(x + k * pitch); }
        /** The column this begins at, or -1. */
        int column(int l, int r, int off) {
            int k = Math.round((l - x) / pitch);
            return k >= 0 && k < n && Math.abs(l - left(k)) <= off && Math.abs(r - left(k) - wide) <= off ? k : -1;
        }
    }

    private List<Found> pictures() {
        // Of a card or a speech bubble, the picture on it counts.
        for (int i = 0; i < leaves.size(); i++) if (leaves.get(i).card()) { Leaf c = leaves.remove(i--); leaves.addAll(c.in); }
        List<Found> out = new ArrayList<>();
        Lattice g = lattice();
        if (g != null) grid(g, out);
        alike();
        for (Leaf f : leaves) {
            if (f.used || !(f.picture() || f.alike) || Math.min(f.w(), f.h()) < dp(26) || Math.max(f.w(), f.h()) < dp(f.round ? 40 : 54)) continue;
            if (f.h() < dp(54) && f.w() > 2.2 * f.h() && !cutOff(f)) continue;                   // a colourful button, a line of badges
            boolean over = false;
            for (Found o : out) if (share(f.l, f.t, f.r, f.b, o) > 0.3) over = true;
            if (!over) out.add(new Found(f.round ? Kind.ROUND : Kind.PICTURE, f.l, f.t, f.r, f.b, false));
        }
        return out;
    }

    /** Covers in a list of songs: when most of them are pictures, the one that has only one colour is a picture too. */
    private void alike() {
        int off = dp(2);
        for (Leaf a : leaves) {
            if (a.picture() || !a.solid() || a.round || a.w() < dp(40) || a.w() > 0.3 * w || a.h() < dp(26)) continue;
            int yes = 0, no = 0;
            for (Leaf x : leaves) if (x != a && Math.abs(x.l - a.l) <= off && Math.abs(x.w() - a.w()) <= off && (Math.abs(x.h() - a.h()) <= off || a.h() < x.h() && cutOff(a))) { if (x.picture()) yes++; else no++; }
            a.alike = yes >= 2 && yes > no;
        }
    }

    /** Only a part of it is to be seen, because a bar begins there or the page ends. */
    private boolean cutOff(Leaf f) {
        for (int k = 0; k < 2; k++) {
            int y = k == 0 ? f.t - 1 : f.b;
            if (y < 0 || y >= h) return true;
            int n = 0, other = 0;
            for (int x = f.l; x < f.r; x += 2) { n++; if (!like(px[y * w + x], page, SAME)) other++; }
            if (other > 0.5 * n) return true;
        }
        return false;
    }

    /** How much of the smaller one of the two lies on the other. */
    private static double share(int l, int t, int r, int b, Found o) {
        int x = Math.min(r, o.r) - Math.max(l, o.l), y = Math.min(b, o.b) - Math.max(t, o.t);
        return x <= 0 || y <= 0 ? 0 : (double) x * y / Math.min((r - l) * (double) (b - t), (o.r - o.l) * (double) (o.b - o.t));
    }

    /** The columns most of the photos stand in, or null when there's no such order. */
    private Lattice lattice() {
        Lattice best = null;
        double score = 0;
        int off = dp(3);
        for (Leaf a : leaves) {
            if (!a.solid() || a.round || a.w() < dp(40) || a.h() < dp(20) || a.w() > w * 0.52) continue;
            for (Leaf c : leaves) {
                if (c == a || !c.solid() || c.round || c.l <= a.l || Math.abs(c.t - a.t) > off && Math.abs(c.b - a.b) > off || Math.abs(c.w() - a.w()) > off) continue;
                int pitch = c.l - a.l, gap = pitch - a.w();
                if (gap < 0 || gap > Math.max(dp(16), a.w() / 5)) continue;
                Lattice g = new Lattice();
                g.wide = a.w();
                g.pitch = pitch;
                g.gap = gap;
                g.x = a.l;
                while (g.x - pitch >= -off) g.x -= pitch;
                g.x = Math.max(0, g.x);
                g.n = 0;
                while (g.left(g.n) + g.wide <= w + off) g.n++;
                if (g.n < 2) continue;
                // The same margin on both sides, or it's only a part of something else.
                float right = w - (g.left(g.n - 1) + g.wide);
                if (Math.abs(right - g.x) > dp(12)) continue;
                double s = 0;
                for (Leaf x : leaves) if (x.solid() && x.h() >= dp(20) && g.column(x.l, x.r, off) >= 0) s += x.picture() ? 1 : 0.4;
                if (s > score) { score = s; best = g; }
            }
        }
        if (best == null) return null;
        // How high they are: what most of them say, and not the ones the edge of the page cuts off.
        int[] high = new int[h + 1];
        int top = 0, pictures = 0, all = 0;
        for (Leaf x : leaves) if (x.solid() && x.h() >= dp(20) && best.column(x.l, x.r, off) >= 0) { all++; if (x.picture()) pictures++; for (int i = Math.max(0, x.h() - 1); i <= Math.min(h, x.h() + 1); i++) high[i]++; }
        for (int i = 0; i <= h; i++) if (high[i] > top || high[i] == top && high[i] > 0 && i > best.high) { top = high[i]; best.high = i; }
        best.even = top * 2 >= all;
        // The columns exactly: the line that fits all of them best.
        double sk = 0, sl = 0, skk = 0, skl = 0;
        int m = 0;
        for (Leaf x : leaves) { int k = x.solid() && x.h() >= dp(20) ? best.column(x.l, x.r, off) : -1; if (k < 0) continue; m++; sk += k; sl += x.l; skk += k * k; skl += k * (double) x.l; }
        double det = m * skk - sk * sk;
        if (det > 0) { double by = (m * skl - sk * sl) / det; best.pitch = (float) by; best.x = (float) ((sl - by * sk) / m); }
        // The colour between them, which may not be the one at the top of the page.
        int[] same = new int[leaves.size()];
        int most = 0;
        for (int i = 0; i < same.length; i++) { Leaf a = leaves.get(i); if (!a.solid() || best.column(a.l, a.r, off) < 0) continue; for (Leaf x : leaves) if (x.around == a.around && best.column(x.l, x.r, off) >= 0) same[i]++; if (same[i] > most) { most = same[i]; page = a.around; } }
        return pictures * 2 < all || pictures < 2 ? null : best;
    }

    /** Every place of the grid that has something in it. */
    private void grid(Lattice g, List<Found> out) {
        int off = dp(3);
        if (!g.even) return;                                  // two columns of pictures with different heights: each one stands for itself
        List<int[]> rows = new ArrayList<>(), covered = new ArrayList<>();                 // from, to
        for (Leaf x : leaves) {
            if (!x.solid() || x.h() < dp(20) || x.h() > g.high + off || g.column(x.l, x.r, off) < 0) continue;
            addRow(rows, x.t, x.b);
        }
        // Something lies over a few of them, so the lines between them don't go all the way through.
        for (Leaf x : leaves) {
            if (x.page > 0.45 || x.w() <= g.wide + off && x.h() <= g.high + off || x.l > g.x + off + (g.n - 1) * g.pitch) continue;
            int from = Math.round((x.l - g.x) / g.pitch), to = Math.min(g.n - 1, (int) ((x.r - 1 - g.x) / g.pitch));
            if (from < 0 || Math.abs(x.l - g.left(from)) > off && Math.abs(x.r - g.left(to) - g.wide) > off) continue;
            if (x.h() <= g.high + off) { if (lines(x, g, from, to) > 0.25) covered.add(addRow(rows, x.t, x.b)); continue; }
            int pitch = g.high + g.gap, at = 0;
            double top = 0;
            for (int i = 0; i < pitch; i++) {                 // where the lines across are
                double s = 0;
                int n = 0;
                for (int y = x.t + i; y < x.b; y += pitch) { s += pageIn(y, x.l, x.r); n++; }
                if (n > 0 && s / n > top) { top = s / n; at = i; }
            }
            if (top < 0.25) continue;
            for (int y = x.t + at - g.high; y < x.b; y += pitch) if (Math.min(x.b, y + g.high) - Math.max(x.t, y) >= dp(20)) covered.add(addRow(rows, Math.max(x.t, y), Math.min(x.b, y + g.high)));
        }
        rows.sort((a, b) -> Integer.compare(a[0], b[0]));
        // Rows between two others with nothing but dark photos on a dark page.
        for (int i = 0; i + 1 < rows.size(); i++) {
            int a = rows.get(i)[1], room = rows.get(i + 1)[0] - a, pitch = g.high + g.gap, n = Math.round((room - g.gap) / (float) pitch);
            if (n < 1 || Math.abs(room - g.gap - n * pitch) > off) continue;
            for (int k = 0; k < n; k++) { int t = a + g.gap + k * pitch; if (allOver(g, t, t + g.high)) rows.add(i + 1 + k, new int[] {t, t + g.high}); }
        }
        for (int[] o : rows) {
            // Where something floats over the row, only what's filled up to its edges counts.
            boolean over = covered.contains(o);
            int last = -1, full = 0;
            for (int k = 0; k < g.n; k++) {
                boolean all = filled(g.left(k), o[0], g.left(k) + g.wide, o[1]);
                if (all) full++;
                if (all || !over && spread(g.left(k), o[0], g.left(k) + g.wide, o[1])) last = k;
            }
            if (full * 2 < last + 1) continue;                // a line of writing, or a button that only stands where a photo could
            for (int k = 0; k <= last; k++) {
                int l = Math.max(0, g.left(k)), r = Math.min(w, g.left(k) + g.wide);
                Found f = new Found(Kind.PICTURE, l, o[0], r, o[1], true);
                out.add(f);
                for (Leaf x : leaves) if (share(x.l, x.t, x.r, x.b, f) > 0.5) x.used = true;
            }
        }
    }

    /** Something in at least three of its four quarters. A round button that floats over an empty place is only in two. */
    private boolean spread(int l, int t, int r, int b) {
        int x = (l + r) / 2, y = (t + b) / 2;
        return (something(l, t, x, y) ? 1 : 0) + (something(x, t, r, y) ? 1 : 0) + (something(l, y, x, b) ? 1 : 0) + (something(x, y, r, b) ? 1 : 0) >= 3;
    }

    /** There's something of it along all four sides. */
    private boolean filled(int l, int t, int r, int b) {
        l = Math.max(0, l); r = Math.min(w, r);
        int cx = (r - l) / 8, cy = (b - t) / 8, in = dp(2);           // without the corners, which may be round
        return some(l + cx, t, r - cx, t + in) && some(l + cx, b - in, r - cx, b) && some(l, t + cy, l + in, b - cy) && some(r - in, t + cy, r, b - cy);
    }

    private boolean some(int l, int t, int r, int b) {
        int n = 0, other = 0;
        for (int y = t; y < b; y++) for (int x = l; x < r; x++) { n++; if (px[y * w + x] != page) other++; }
        return other > 0.05 * n;
    }

    private static int[] addRow(List<int[]> rows, int t, int b) {
        for (int[] o : rows) if (Math.min(o[1], b) - Math.max(o[0], t) > 0.5 * Math.min(o[1] - o[0], b - t)) { o[0] = Math.min(o[0], t); o[1] = Math.max(o[1], b); return o; }
        int[] row = {t, b};
        rows.add(row);
        return row;
    }

    /** How much of a line across has the page's colour. */
    private double pageIn(int y, int l, int r) {
        int n = 0;
        for (int x = l; x < r; x++) if (like(px[y * w + x], page, SAME)) n++;
        return (double) n / (r - l);
    }

    /** The same for the lines between the columns, in the middle of each gap. */
    private double lines(Leaf f, Lattice g, int from, int to) {
        double s = 0;
        for (int k = from; k < to; k++) { int x = g.left(k) + g.wide + g.gap / 2, n = 0; for (int y = f.t; y < f.b; y++) if (like(px[y * w + x], page, SAME)) n++; s += (double) n / f.h(); }
        return to > from ? s / (to - from) : 0;
    }

    /** Something at the top, in the middle and at the bottom of the same place, so it isn't a line of writing. */
    private boolean allOver(Lattice g, int t, int b) {
        int third = (b - t) / 3;
        for (int k = 0; k < g.n; k++) if (something(g.left(k), t, g.left(k) + g.wide, t + third) && something(g.left(k), t + third, g.left(k) + g.wide, b - third) && something(g.left(k), b - third, g.left(k) + g.wide, b)) return true;
        return false;
    }

    /** Not only the page's own colour. */
    private boolean something(int l, int t, int r, int b) {
        l = Math.max(0, l); r = Math.min(w, r);
        int n = 0, other = 0, sx = Math.max(1, (r - l) / 40), sy = Math.max(1, (b - t) / 40);
        for (int y = t; y < b; y += sy) for (int x = l; x < r; x += sx) { n++; if (!like(px[y * w + x], page, 0)) other++; }
        return other > 0.03 * n;
    }

    // ------------------------------------------------------------------ buttons

    /** Round and square areas of one colour, as big as a button: a round play button, a square with a plus in it. */
    private void buttons(List<Found> out) {
        int W = w / 2, H = h / 2;
        int[] up = new int[W * H];
        for (int y = 0, i = 0; y < H; y++) for (int x = 0; x < W; x++, i++) {
            int p = px[y * 2 * w + x * 2];
            up[i] = i;
            if (x > 0 && like(p, px[y * 2 * w + x * 2 - 2], SAME)) up[i] = root(up, i - 1);
            if (y > 0 && like(p, px[(y * 2 - 2) * w + x * 2], SAME)) { int a = root(up, i), b = root(up, i - W); if (a < b) up[b] = a; else up[a] = b; }
        }
        int[] area = new int[W * H], hull = new int[W * H], l = new int[W * H], r = new int[W * H], t = new int[W * H], b = new int[W * H], from = new int[W * H], to = new int[W * H], row = new int[W * H];
        List<Integer> ids = new ArrayList<>();
        for (int y = 0, i = 0; y < H; y++) for (int x = 0; x < W; x++, i++) {
            int k = up[i] = root(up, i);
            if (area[k]++ == 0) { l[k] = r[k] = from[k] = to[k] = x; t[k] = row[k] = y; ids.add(k); }
            if (row[k] != y) { hull[k] += to[k] - from[k] + 1; from[k] = x; row[k] = y; }
            to[k] = x;
            b[k] = y;
            if (x < l[k]) l[k] = x;
            if (x > r[k]) r[k] = x;
        }
        for (int k : ids) {
            int bw = r[k] - l[k] + 1, bh = b[k] - t[k] + 1;
            if (bw < dp(14) || bh < dp(14) || bw > dp(48) || bh > dp(48) || bw > 1.25 * bh || bh > 1.25 * bw) continue;
            hull[k] += to[k] - from[k] + 1;
            double full = (double) hull[k] / (bw * bh);
            if (area[k] < 0.45 * hull[k] || full < 0.72 || full > 0.86 && full < 0.9) continue;
            Found f = new Found(Kind.BUTTON, l[k] * 2, t[k] * 2, Math.min(w, r[k] * 2 + 2), Math.min(h, b[k] * 2 + 2), false);
            if (!standsOut(f, px[t[k] * 2 * w + (from[k] + to[k])])) continue;
            boolean over = false;
            for (Found o : out) if (share(f.l, f.t, f.r, f.b, o) > 0.3 && (o.r - o.l) * (double) (o.b - o.t) < 0.5 * w * h) over = true;
            if (!over) out.add(f);
        }
    }

    /** What's right around it looks different. In a smooth sky, areas of one colour begin and end anywhere. */
    private boolean standsOut(Found f, int c) {
        int n = 0, other = 0, out = dp(2);
        for (int i = 0; i < 16; i++) {
            double a = Math.PI * i / 8, x = Math.cos(a), y = Math.sin(a), m = Math.max(Math.abs(x), Math.abs(y));
            for (int k = 0; k < 2; k++) {                     // just outside of a circle, and of a square
                double q = k == 0 ? 1 : 1 / m;
                int X = (int) Math.round((f.l + f.r) / 2.0 + x * q * ((f.r - f.l) / 2.0 + out)), Y = (int) Math.round((f.t + f.b) / 2.0 + y * q * ((f.b - f.t) / 2.0 + out));
                if (X < 0 || Y < 0 || X >= w || Y >= h) continue;
                n++;
                if (!like(px[Y * w + X], c, 9)) other++;
            }
        }
        return other >= 0.6 * n;
    }

    private static int root(int[] up, int i) { while (up[i] != i) i = up[i] = up[up[i]]; return i; }
}
