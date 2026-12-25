package com.talkpoint;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What's on the screen, put together from three sides: Android's own list, the words the text reader saw, and the pictures and
 * buttons that PictureFinder saw. Each thing is in it once, with a name if there is one, and where it is.
 *
 * Android knows names and what can be tapped, so what it says counts. The reader gives a name to a button that has none, and
 * together with the pictures it adds what Android doesn't list at all, as in games, in videos and on some web pages.
 *
 * [feature: look at the screen] Plain Java, so it can be tested on a computer. ScreenTold says it in words.
 */
final class ScreenMap {

    /** One thing of Android's list, just as it is. They come in Android's order: what's inside another one follows it, one level deeper. */
    static final class Listed {
        String kind = "", text = "", says = "", hint = "", id = "";      // its class, its words, its description, what a box asks for, the app's name for it
        int l, t, r, b, deep;
        boolean taps, types, ticks, on, slides, scrolls;
        Object node;
        long area() { return Math.max(0, r - l) * (long) Math.max(0, b - t); }
        String own() { return !text.isEmpty() ? text : !says.isEmpty() ? says : types ? hint : ""; }
        boolean image() { return kind.endsWith("ImageView") || kind.equals("Image"); }
    }

    /** The page as Android tells it. low: where the keyboard begins, or the end of the page. */
    static final class Page {
        String pkg = "", app = "", title = "";
        int w, h, low;
        float dp = 3;
        boolean box, home;              // box: a small window that asks something. home: the page with the apps on it
        final List<Listed> listed = new ArrayList<>();
    }

    enum What { BUTTON, BOX, SWITCH, SLIDER, TEXT, PICTURE }

    static final class Thing {
        What what;
        String name = "", more = "";    // more: the other words on it
        int l, t, r, b, wl, wr;         // wl, wr: from where to where its words go
        boolean taps, on, image, seen;  // image: there's a picture on it. seen: only the picture of the screen showed it
        Object node;
        long area() { return Math.max(0, r - l) * (long) Math.max(0, b - t); }
        int x() { return (l + r) / 2; }
        int y() { return (t + b) / 2; }
        boolean has(int x, int y) { return x >= l && x < r && y >= t && y < b; }
        @Override public String toString() { return what + (seen ? "*" : "") + (name.isEmpty() ? "" : " “" + name + "”") + (taps ? "" : " (no tap)"); }
    }

    final Page page;
    final List<Thing> things = new ArrayList<>();        // in the order people read
    final List<int[]> pictures = new ArrayList<>();      // every picture that was seen or listed: l, t, r, b
    int listed, read, found;                             // how many came from where, for the log

    private ScreenMap(Page p) { page = p; }

    /** lines: what the text reader saw. pics: what PictureFinder saw, in dots of the screen, {l, t, r, b, kind: 0 picture, 1 round picture, 2 button}. */
    static ScreenMap of(Page p, List<SeenText.Line> lines, List<int[]> pics) {
        ScreenMap m = new ScreenMap(p);
        if (p.low <= 0) p.low = p.h;
        m.takeList();
        m.takeWords(lines);
        m.takePictures(pics);
        m.once();
        m.sort();
        return m;
    }

    // ------------------------------------------------------------------ Android's list

    private static final Pattern TIME = Pattern.compile("(?:\\d{1,2}[:.]\\d{2}(?:[:.]\\d{2})?\\s?(?:am|pm|a\\.m\\.|p\\.m\\.)?|\\d{1,2}\\s?(?:am|pm)|\\d{1,3}\\s?(?:s|m|h|d|w|min|mins|hr|hrs|sec|secs)|now|just now|yesterday|today)", Pattern.CASE_INSENSITIVE);

    static boolean time(String s) { return TIME.matcher(s.trim()).matches(); }

    private static String tidy(String s) { return s == null ? "" : s.replaceAll("[\\s\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]+", " ").trim(); }

    /** As big as the page: a page with that name, not a button. */
    private boolean whole(Listed n) { return n.area() > 0.6 * page.w * page.h; }

    private void takeList() {
        List<Listed> all = page.listed;
        int n = all.size();
        Thing[] of = new Thing[n];
        for (int i = 0; i < n; i++) {
            Listed a = all.get(i);
            a.text = tidy(a.text); a.says = tidy(a.says); a.hint = tidy(a.hint);
            if (a.r <= a.l || a.b <= a.t) continue;
            if (!(a.taps || a.types || a.ticks || a.slides) || whole(a) && !a.types) continue;
            Thing t = new Thing();
            t.what = a.types ? What.BOX : a.ticks ? What.SWITCH : a.slides ? What.SLIDER : What.BUTTON;
            t.taps = true;
            t.on = a.on;
            t.l = a.l; t.t = a.t; t.r = a.r; t.b = a.b;
            t.wl = a.l; t.wr = a.r;
            t.node = a.node;
            // The same thing twice, one in the other: it's one.
            for (int j = i - 1, deep = a.deep; j >= 0 && deep > 0; j--) {
                if (all.get(j).deep >= deep) continue;
                deep = all.get(j).deep;
                Thing o = of[j];
                if (o == null) continue;
                if (Math.abs(o.l - t.l) + Math.abs(o.t - t.t) + Math.abs(o.r - t.r) + Math.abs(o.b - t.b) <= 8 * page.dp) {
                    if (o.what == What.BUTTON && t.what != What.BUTTON) { o.what = t.what; o.on = t.on; o.node = t.node; }
                    of[i] = o;
                }
                break;
            }
            if (of[i] == null) { of[i] = t; things.add(t); listed++; }
        }
        // Names: its own words, or the ones inside it that don't belong to another button in there.
        for (int i = 0; i < n; i++) {
            Listed a = all.get(i);
            if (a.r <= a.l || a.b <= a.t) continue;
            Thing t = of[i];
            for (int j = i, deep = a.deep + 1; t == null && j >= 0; j--) if (all.get(j).deep < deep) { deep = all.get(j).deep; t = of[j]; }
            String own = a.types && !a.text.isEmpty() && !a.hint.isEmpty() && !a.hint.equals(a.text) ? a.hint : a.own();
            if (t != null) {
                if (a.image() && a.area() >= 0.3 * t.area() && Math.min(a.r - a.l, a.b - a.t) >= 40 * page.dp) t.image = true;
                if (a.types && !a.text.isEmpty() && !own.equals(a.text)) t.more = a.text;
                word(t, own, a);
                if (!a.text.isEmpty() && !a.types) word(t, a.says, a);         // "2", and "2 unread messages" for whoever can't see it
            } else if (!own.isEmpty() && !whole(a)) {
                Thing x = new Thing();
                x.what = a.image() ? What.PICTURE : What.TEXT;
                x.image = a.image();
                x.name = own;
                x.l = x.wl = a.l; x.t = a.t; x.r = x.wr = a.r; x.b = a.b;
                x.node = a.node;
                // A web page tells the same words once for the line and once for what's in it.
                boolean twice = false;
                for (Thing o : things) if (!o.taps && o.has(x.x(), x.y()) && contains(o.name, own)) twice = true;
                if (!twice) { things.add(x); listed++; }
            }
        }
        // A button without a name: the app's own name for it often says what it is.
        for (int i = 0; i < n; i++) if (of[i] != null && of[i].name.isEmpty() && of[i].r - of[i].l < 0.45 * page.w) of[i].name = Icons.fromId(all.get(i).id);
        for (Thing t : things) if (t.image && t.taps && t.r - t.l >= 40 * page.dp && t.what == What.BUTTON && (t.name.isEmpty() || GENERIC.matcher(t.name).matches() || t.more.isEmpty() && t.b - t.t > 90 * page.dp)) t.what = What.PICTURE;
    }

    /** What apps call a picture when they don't know what's on it. */
    private static final Pattern GENERIC = Pattern.compile("(?:image|photo|picture|video|thumbnail|img|icon|button|unlabell?ed|graphic|imageview|image view|no description|gif|sticker|media|view|item|card|banner|logo)(?: \\d+)?|photo taken on .*|(?:image|photo|video) (?:from|of|by|taken).*", Pattern.CASE_INSENSITIVE);

    private static boolean contains(String all, String part) { return (" " + Fuzzy.normalize(all) + " ").contains(" " + Fuzzy.normalize(part) + " "); }

    private void word(Thing t, String w, Listed from) {
        if (w.isEmpty() || contains(t.name, w) && !Fuzzy.normalize(w).isEmpty() || t.more.contains(w)) return;
        // "10:45" isn't what a chat is called.
        if (t.name.isEmpty() && !time(w) || !t.name.isEmpty() && time(t.name) && t.more.isEmpty()) {
            if (!t.name.isEmpty()) t.more = t.name;
            t.name = w;
            t.wl = from.l; t.wr = from.r;
        } else if (t.name.isEmpty()) { t.name = w; t.wl = from.l; t.wr = from.r; }
        else if (t.more.length() < 300) t.more = t.more.isEmpty() ? w : t.more + ", " + w;
    }

    // ------------------------------------------------------------------ the text reader's words

    /** Nearly the same words: "P1ay now" and "Play now". */
    private static boolean alike(String read, String is) {
        String a = SeenText.plain(read), b = SeenText.plain(is);
        if (a.isEmpty() || b.isEmpty()) return a.equals(b);
        return b.contains(a) || a.contains(b) && b.length() > 0.5 * a.length() || Fuzzy.ratio(a.replace(" ", ""), b.replace(" ", "")) >= 0.6 || Fuzzy.score(a, b) >= 0.72;
    }

    private static final class Words { String text = ""; int l = Integer.MAX_VALUE, t = Integer.MAX_VALUE, r, b, lines, part; int high() { return lines == 0 ? b - t : (b - t) / lines; } }

    private void takeWords(List<SeenText.Line> lines) {
        List<Words> left = new ArrayList<>();
        for (SeenText.Line line : lines) {
            Words w = new Words();
            w.text = tidy(line.text());
            w.lines = 1;
            w.part = line.part;
            for (SeenText.Word x : line.words) { w.l = Math.min(w.l, x.l); w.t = Math.min(w.t, x.t); w.r = Math.max(w.r, x.r); w.b = Math.max(w.b, x.b); }
            if (w.text.isEmpty() || w.b <= w.t || w.t >= page.low) continue;
            if (!w.text.matches(".*[\\p{L}\\p{N}].*")) continue;                  // a line or a dot that looked like a letter
            int x = (w.l + w.r) / 2, y = (w.t + w.b) / 2;
            // Android has these words already, and they're the better ones.
            Listed at = null;
            for (Listed a : page.listed) if (!a.own().isEmpty() && x >= a.l && x < a.r && y >= a.t - 4 * page.dp && y < a.b + 4 * page.dp && (at == null || a.area() <= at.area())) at = a;
            if (at != null && !whole(at)) {
                boolean tight = at.b - at.t <= 3 * (w.b - w.t);
                if (tight && !GENERIC.matcher(at.own()).matches() || alike(w.text, at.own())) continue;
            }
            Thing in = null;
            for (Thing a : things) if (a.has(x, y) && a.taps && (in == null || a.area() < in.area())) in = a;
            if (in != null) {
                if (alike(w.text, in.name) || !in.more.isEmpty() && alike(w.text, in.more)) continue;
                boolean big = in.area() > 0.25 * page.w * page.h;
                if (!big && (in.name.isEmpty() || GENERIC.matcher(in.name).matches())) { if (!in.name.isEmpty()) in.more = in.name; in.name = w.text; in.wl = w.l; in.wr = w.r; read++; continue; }
                if (!big) { if (in.more.length() < 300) in.more = in.more.isEmpty() ? w.text : in.more + ", " + w.text; continue; }
            }
            left.add(w);
        }
        // What Android doesn't list. Lines that belong together and are more than a name are one text.
        for (int i = 0; i < left.size(); ) {
            int e = i + 1;
            while (e < left.size() && left.get(e).part == left.get(i).part) e++;
            List<Words> part = left.subList(i, e);
            int words = 0;
            for (Words w : part) words += w.text.split(" ").length;
            if (part.size() > 1 && words > 5 * part.size() || part.size() > 3 && words > 3.5 * part.size()) {
                Words all = new Words();
                StringBuilder s = new StringBuilder();
                for (Words w : part) { s.append(s.length() == 0 ? "" : " ").append(w.text); all.l = Math.min(all.l, w.l); all.t = Math.min(all.t, w.t); all.r = Math.max(all.r, w.r); all.b = Math.max(all.b, w.b); all.lines++; }
                all.text = s.toString();
                add(all, false);
            } else for (Words w : part) add(w, w.text.split(" ").length <= 5 && w.text.length() <= 40 && !time(w.text) && !w.text.matches(".* .* .*[.?:,]"));
            i = e;
        }
    }

    private void add(Words w, boolean taps) {
        Thing t = new Thing();
        t.what = taps ? What.BUTTON : What.TEXT;
        t.taps = taps;
        t.seen = true;
        t.name = w.text;
        t.l = t.wl = w.l; t.t = w.t; t.r = t.wr = w.r; t.b = w.b;
        things.add(t);
        read++;
    }

    // ------------------------------------------------------------------ pictures and buttons

    /** How much of both together the two have in common. */
    private static double common(Thing a, int l, int t, int r, int b) {
        long x = Math.min(a.r, r) - Math.max(a.l, l), y = Math.min(a.b, b) - Math.max(a.t, t);
        if (x <= 0 || y <= 0) return 0;
        double i = x * (double) y;
        return i / (a.area() + (r - l) * (double) (b - t) - i);
    }

    private void takePictures(List<int[]> pics) {
        for (int[] p : pics) {
            int l = p[0], t = p[1], r = Math.min(page.w, p[2]), b = Math.min(page.low, p[3]), kind = p[4];
            if (r - l < 16 * page.dp || b - t < 16 * page.dp) continue;
            long area = (r - l) * (long) (b - t);
            boolean all = area > 0.6 * page.w * page.h;
            if (kind == 0) pictures.add(new int[] {l, t, r, b});
            Thing same = null, in = null;
            for (Thing x : things) {
                if (!x.taps || x.seen) continue;
                if (common(x, l, t, r, b) >= 0.5 && (same == null || common(x, l, t, r, b) > common(same, l, t, r, b))) same = x;
                if (x.has((l + r) / 2, (t + b) / 2) && x.area() >= 0.7 * area && (in == null || x.area() < in.area())) in = x;
            }
            if (same != null) { if (kind == 0) { same.image = true; if (same.what == What.BUTTON && (same.name.isEmpty() || GENERIC.matcher(same.name).matches() || same.more.isEmpty() && same.b - same.t > 90 * page.dp)) same.what = What.PICTURE; } continue; }
            // It stands on something that can be tapped anyway, such as a row in a list.
            if (in != null && in.area() <= (kind == 0 ? 6 : 12) * area) { if (kind == 0) in.image = true; continue; }
            Thing x = new Thing();
            x.what = kind == 2 ? What.BUTTON : What.PICTURE;
            x.image = kind != 2;
            x.taps = !all;                                    // what's behind everything else is no button
            x.seen = true;
            x.l = x.wl = l; x.t = t; x.r = x.wr = r; x.b = b;
            // Words in it are its name, unless it's as big as the page.
            if (!all) for (int i = 0; i < things.size(); i++) {
                Thing o = things.get(i);
                if (!x.has(o.x(), o.y()) || o.taps && !o.seen || o.area() > area) continue;
                if (o.what == What.PICTURE && !o.seen) { if (x.name.isEmpty() || GENERIC.matcher(x.name).matches()) x.name = o.name; }
                else if (x.name.isEmpty()) x.name = o.name;
                else x.more = x.more.isEmpty() ? o.name : x.more + ", " + o.name;
                things.remove(i--);
            }
            things.add(x);
            found++;
        }
        // Pictures that Android lists and the finder didn't see, or that nobody looked for.
        for (Thing x : things) {
            if (!x.image || x.seen || Math.min(x.r - x.l, x.b - x.t) < 56 * page.dp || x.area() > 0.75 * page.w * page.h) continue;
            boolean has = false;
            for (int[] p : pictures) if (common(x, p[0], p[1], p[2], p[3]) > 0.3 || x.has((p[0] + p[2]) / 2, (p[1] + p[3]) / 2)) has = true;
            if (!has) pictures.add(new int[] {x.l, x.t, x.r, x.b});
        }
    }

    /** Each thing only once, whoever told of it. */
    private void once() {
        for (int i = 0; i < things.size(); i++) for (int j = i + 1; j < things.size(); j++) {
            Thing a = things.get(i), b = things.get(j);
            if (common(a, b.l, b.t, b.r, b.b) < 0.75) continue;
            Thing keep = a.seen && !b.seen || a.seen == b.seen && !a.taps && b.taps ? b : a, go = keep == a ? b : a;
            if (keep.name.isEmpty()) keep.name = go.name;
            else if (!go.name.isEmpty() && !alike(go.name, keep.name) && !keep.taps) continue;                    // two different texts over one another
            if (go.image) keep.image = true;
            keep.taps |= go.taps;
            things.remove(go);
            if (go == a) { i--; break; }
            j--;
        }
    }

    /** Top to bottom, and what stands next to each other from left to right. */
    private void sort() {
        List<Thing> rest = new ArrayList<>(things), out = new ArrayList<>();
        rest.sort((a, b) -> a.t != b.t ? Integer.compare(a.t, b.t) : Integer.compare(a.l, b.l));
        while (!rest.isEmpty()) {
            Thing first = rest.get(0);
            int until = first.t + Math.min(first.b - first.t, Math.round(120 * page.dp)) / 2 + 1;
            List<Thing> row = new ArrayList<>();
            for (Thing x : rest) if (x.t < until && (x == first || x.t < first.t + 12 * page.dp || x.b <= first.b + 12 * page.dp)) row.add(x);
            rest.removeAll(row);
            row.sort((a, b) -> a.l != b.l ? Integer.compare(a.l, b.l) : Integer.compare(a.t, b.t));
            out.addAll(row);
        }
        things.clear();
        things.addAll(out);
    }

    // ------------------------------------------------------------------ asked for

    /** What gets a number, in the order people read. */
    List<Thing> tappable() {
        List<Thing> out = new ArrayList<>();
        for (Thing t : things) if (t.taps && out.size() < 120) out.add(t);
        return out;
    }

    private static final Pattern NTH = Pattern.compile("(?:the )?(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|last|big|biggest|1st|2nd|3rd|4th|5th|6th|7th|8th|9th|10th|top|newest|latest|bottom)(?: big)? (picture|photo|image|pic|video|button|box|field|switch|one|message)|(?:the )?(picture|photo|image|pic|video|button) (?:number )?(\\w+)|(?:the |this |that )?(picture|photo|image|pic|video)");
    private static final String[] ORDER = {"first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth"};
    /** "Search" doesn't mean "Voice search". */
    private static final Pattern SENSES = Pattern.compile("\\b(voice|mic|microphone|camera|lens|qr|scanner)\\b");

    /** The things that are called this, the best first. More than one means that it can't be told which is meant. Empty when there's none. */
    List<Thing> find(String said) {
        String q = Fuzzy.normalize(said).replaceFirst("^(?:the|a|an|on) ", ""), bare = q.replaceFirst(" (?:button|icon|tab|link|option|picture|photo|image|box|field|switch)$", "");
        List<Thing> out = new ArrayList<>();
        Matcher m = NTH.matcher(q);
        if (m.matches()) { Thing t = nth(m); if (t != null) { out.add(t); return out; } }
        double[] score = new double[things.size()];
        double best = 0;
        for (int i = 0; i < score.length; i++) {
            Thing t = things.get(i);
            if (t.name.isEmpty()) continue;
            double s = Math.max(fits(q, t.name), bare.equals(q) ? 0 : fits(bare, t.name) - 0.01);
            if (!t.more.isEmpty()) for (String x : t.more.split(", ")) s = Math.max(s, fits(q, x) - 0.03);
            if (!t.taps) s -= 0.04;
            score[i] = s;
            best = Math.max(best, s);
        }
        if (best < 0.74) return out;
        List<Integer> at = new ArrayList<>();
        for (int i = 0; i < score.length; i++) if (score[i] >= best - 0.05) at.add(i);
        at.sort((a, b) -> Double.compare(score[b], score[a]));
        for (int i : at) if (out.size() < 9) out.add(things.get(i));
        return out;
    }

    /** Where something stands, also when it's only a word in a longer text: "scan the screen for the fees" is "Fees are due on 5 January". The shortest one first. */
    List<Thing> where(String said) {
        List<Thing> out = find(said);
        if (!out.isEmpty()) return out;
        String[] q = SeenText.plain(Fuzzy.normalize(said).replaceFirst("^(?:the|a|an|any|my|our|where|what) ", "")).split(" ");
        if (q[0].isEmpty()) return out;
        for (Thing t : things) {
            String[] w = SeenText.plain(t.name + " " + t.more).split(" ");
            boolean all = true;
            for (String x : q) { boolean has = false; for (String y : w) if (sameWord(x, y)) { has = true; break; } all &= has; }
            if (all) out.add(t);
        }
        out.sort((a, b) -> Integer.compare(a.name.length(), b.name.length()));
        return out.size() > 9 ? new ArrayList<>(out.subList(0, 9)) : out;
    }

    /** "Fee" and "fees", and one letter that the reader got wrong in a longer word. */
    private static boolean sameWord(String a, String b) {
        if (a.equals(b)) return true;
        if (a.length() < 3 || b.length() < 3) return false;
        String x = a.replaceFirst("(?<=[^s])s$", ""), y = b.replaceFirst("(?<=[^s])s$", "");
        if (x.equals(y) || (x + "e").equals(y) || (y + "e").equals(x)) return true;
        if (x.length() != y.length() || x.length() < 5) return false;
        int off = 0;
        for (int i = 0; i < x.length(); i++) if (x.charAt(i) != y.charAt(i)) off++;
        return off == 1;
    }

    /** What stands next to a short word in the same line: "₹450" for "Total". "" when there's nothing, or when it says something by itself already. */
    String beside(Thing t) {
        if (t.name.length() > 30 || t.name.matches(".*\\d.*")) return "";
        Thing best = null;
        for (Thing x : things) {
            if (x == t || x.name.isEmpty() || x.name.length() > 24 || !x.name.matches(".*\\d.*") || x.l < t.r - 6 || Math.abs(x.y() - t.y()) > 0.6 * Math.max(t.b - t.t, x.b - x.t)) continue;
            if (best == null || x.l < best.l) best = x;
        }
        return best == null ? "" : best.name;
    }

    private static double fits(String q, String label) {
        String a = SeenText.plain(q), b = SeenText.plain(label);
        if (a.isEmpty() || b.isEmpty()) return 0;
        double s = a.replace(" ", "").equals(b.replace(" ", "")) ? 1 : a.length() < 3 ? 0 : Fuzzy.score(a, b);
        Matcher m = SENSES.matcher(b);
        while (m.find()) if (!a.contains(m.group(1))) return s - 0.35;
        return s;
    }

    /** "The third picture", "picture 3", "the last one". */
    private Thing nth(Matcher m) {
        String which = m.group(1) != null ? m.group(1) : m.group(4) != null ? m.group(4) : "only", kind = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(5);
        List<Thing> all = new ArrayList<>();
        for (Thing t : things) {
            if (!t.taps) continue;
            boolean is = kind.matches("picture|photo|image|pic|video") ? t.what == What.PICTURE || t.image : kind.equals("button") ? t.what == What.BUTTON : kind.matches("box|field") ? t.what == What.BOX : kind.equals("switch") ? t.what == What.SWITCH
                    : kind.equals("message") ? !t.name.isEmpty() && t.what == What.BUTTON : true;
            if (is) all.add(t);
        }
        if (all.isEmpty()) return null;
        if (which.startsWith("big")) { Thing b = all.get(0); for (Thing t : all) if (t.area() > b.area()) b = t; return b; }
        if (which.equals("only")) return all.size() == 1 ? all.get(0) : null;
        if (which.matches("last|bottom")) return all.get(all.size() - 1);
        if (which.matches("top|newest|latest")) return all.get(0);
        int n = Fuzzy.number(which.replaceFirst("(?<=\\d)(?:st|nd|rd|th)$", ""));
        for (int i = 0; i < ORDER.length; i++) if (ORDER[i].equals(which)) n = i + 1;
        return n >= 1 && n <= all.size() ? all.get(n - 1) : null;
    }

    /** Whether Android's list is still what it was, going by where the things are that can be tapped: l, t, r, b. A new number of likes changes nothing. */
    boolean still(List<int[]> now) {
        int had = 0, have = 0, news = 0;
        for (Thing t : things) if (counts(t)) { had++; for (int[] x : now) if (same(t, x)) { have++; break; } }
        for (int[] x : now) {
            boolean known = (x[2] - x[0]) * (long) (x[3] - x[1]) > 0.6 * page.w * page.h;
            for (Thing t : things) if (!known && counts(t) && same(t, x)) known = true;
            if (!known) news++;
        }
        return have >= 0.9 * had && news <= 0.25 * had + 3;
    }

    /** Android lists it as something to tap. A slider isn't among those. */
    private static boolean counts(Thing t) { return !t.seen && t.taps && t.what != What.SLIDER; }

    private boolean same(Thing t, int[] x) { return Math.abs(x[0] - t.l) + Math.abs(x[1] - t.t) + Math.abs(x[2] - t.r) + Math.abs(x[3] - t.b) <= 8 * page.dp; }

    /** How much Android lists here. With next to nothing, nobody can tell from its list whether the page has changed. */
    boolean poor() { int n = 0; for (Thing t : things) if (counts(t)) n++; return n < 4; }

    /** Whether there's anything that Android doesn't list. */
    boolean more() { for (Thing t : things) if (t.seen && t.taps) return true; return false; }
}
