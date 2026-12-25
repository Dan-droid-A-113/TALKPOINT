package com.talkpoint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What's on the screen at one moment: every window, and everything in them, in the order the app lists it. It knows what a
 * finger at some place would touch, how to describe that thing, and how to find a thing that was described on another day.
 *
 * [feature: record action] Plain Java, so it can be tested on a computer. TalkService fills it in.
 */
final class Scene {

    static final class Thing {
        int at;                                     // its own place in the list
        int up = -1;                                // what it's in, -1 for a window itself
        int win;                                    // which window, 0 is on top
        int order;                                  // among those next to it: more is drawn later, so on top
        String app = "", id = "", text = "", other = "", kind = "";       // other: its description, or the hint of a text box
        int left, top, right, bottom;
        boolean tap, hold, box, check, on, scroll, focus, secret, off;    // off: greyed out
        boolean picked, less, more;                 // [feature: select several] selected, as the app says; whether a list goes on towards its beginning, and towards its end
        int row = -1, col = -1;                     // [feature: select several] its place in the app's own list, when the app says it
        String state = "";                          // [feature: select several] how it is right now, in the app's words: "Selected"
        Object node;                                // Android's own handle for it
        private String name, plain;                 // worked out once, because a page has a thousand things on it
        private Thing title;                        // the words in it that name it

        int cx() { return (left + right) / 2; }
        int cy() { return (top + bottom) / 2; }
        int width() { return right - left; }
        int height() { return bottom - top; }
        long area() { return (long) Math.max(0, width()) * Math.max(0, height()); }
        boolean has(int x, int y) { return x >= left && x < right && y >= top && y < bottom; }
        boolean does() { return tap || hold || box || check; }
        boolean same(Thing t) { return t != null && left == t.left && top == t.top && right == t.right && bottom == t.bottom; }
        /** What's written on it. For a text box that's its hint and not what somebody wrote in it. */
        String label() { return box ? other : text.isEmpty() ? other : text; }
    }

    static final class Found {
        Thing thing;
        double score;
        Thing other;                                // one with another name that fits as well, so it isn't sure which is meant
        boolean sure = true;                        // false: it's only called something like that, "Ghee Masala Dosa" for "Masala Dosa"
        boolean same = true;                        // false: it's called so, but the app's own name for it is another one
        String is = "", was = "";                   // what it's called now, and what it was called then
    }

    /** One that may be it. */
    private static final class May { Thing t; double v; String name = "", is = "", was = ""; boolean sure = true, same = true; }

    final List<Thing> all = new ArrayList<>();
    final int width, height;
    String front = "";                              // the app in front
    int keys = -1;                                  // where the keyboard begins, -1 without one
    private List<List<Integer>> in, kids;           // what's directly in each thing: the topmost first, and in the app's order

    Scene(int width, int height) { this.width = Math.max(1, width); this.height = Math.max(1, height); }

    Thing add(int up, int win) {
        Thing t = new Thing();
        t.at = all.size();
        t.up = up;
        t.win = win;
        all.add(t);
        in = kids = null;
        return t;
    }

    // ------------------------------------------------------------------ what's where

    private List<List<Integer>> inside() {
        if (in != null) return in;
        List<List<Integer>> l = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) l.add(new ArrayList<>());
        for (Thing t : all) if (t.up >= 0) l.get(t.up).add(t.at);
        for (List<Integer> c : l) c.sort((a, b) -> all.get(a).order != all.get(b).order ? all.get(b).order - all.get(a).order : b - a);
        return in = l;
    }

    private List<Integer> kids(int i) {
        if (kids == null) {
            kids = new ArrayList<>();
            for (int k = 0; k < all.size(); k++) kids.add(new ArrayList<>());
            for (Thing t : all) if (t.up >= 0) kids.get(t.up).add(t.at);
        }
        return kids.get(i);
    }

    /** What a finger at this place touches, or null when nothing there says that it does anything. */
    Thing at(int x, int y) {
        int win = window(x, y);
        if (win < 0) return null;
        Thing takes = null, says = null;
        for (Thing t : all) if (t.win == win && t.up < 0) {
            if (takes == null) takes = takes(t.at, x, y, 0);
            Thing s = says(t.at, x, y, 0);
            if (says == null || s != null && s.area() < says.area()) says = s;
        }
        if (takes == null) return says;
        // The whole page takes touches too, to put the keyboard away for example. What's written under the finger says more.
        if (says != null && says != takes && takes.area() > 0.35 * width * height && says.area() < 0.35 * width * height) return says;
        return takes;
    }

    /** The topmost window there. */
    private int window(int x, int y) {
        int best = -1;
        for (Thing t : all) if (t.up < 0 && t.has(x, y) && (best < 0 || t.win < best)) best = t.win;
        return best;
    }

    /** Like Android itself: the topmost thing that takes touches gets it, and what doesn't take any lets them through. */
    private Thing takes(int i, int x, int y, int deep) {
        Thing t = all.get(i);
        if (deep > 80 || !t.has(x, y)) return null;
        for (int c : inside().get(i)) { Thing h = takes(c, x, y, deep + 1); if (h != null) return h; }
        return t.does() ? t : null;
    }

    private Thing says(int i, int x, int y, int deep) {
        Thing t = all.get(i);
        if (deep > 80 || !t.has(x, y)) return null;
        for (int c : inside().get(i)) { Thing h = says(c, x, y, deep + 1); if (h != null) return h; }
        return t.label().isEmpty() ? null : t;
    }

    /** What scrolls around this thing, itself included. */
    Thing scroller(Thing t) {
        for (Thing u = t; u != null; u = u.up < 0 ? null : all.get(u.up)) if (u.scroll) return u;
        return null;
    }

    Thing scrollerAt(int x, int y) {
        int win = window(x, y);
        Thing best = null;
        for (Thing t : all) if (t.win == win && t.scroll && t.has(x, y) && (best == null || t.area() <= best.area())) best = t;
        return best;
    }

    private boolean holds(Thing outer, Thing t) {
        for (Thing u = t; u != null; u = u.up < 0 ? null : all.get(u.up)) if (u == outer) return true;
        return false;
    }

    /** Where to touch this thing: where the finger was then, or another part of it when something lies over that now. Null when it's covered. */
    int[] touch(Thing t, float px, float py) {
        float[][] tries = {{px, py}, {0.5f, 0.5f}, {0.25f, 0.5f}, {0.75f, 0.5f}, {0.5f, 0.25f}, {0.5f, 0.75f}};
        for (float[] p : tries) {
            int x = clamp(t.left + Math.round(p[0] * t.width()), t.left, t.right - 1), y = clamp(t.top + Math.round(p[1] * t.height()), t.top, t.bottom - 1);
            if (x < 0 || y < 0 || x >= width || y >= height || keys >= 0 && y >= keys) continue;
            Thing h = at(x, y);
            if (h != null && (h == t || h.same(t) || holds(t, h) || holds(h, t) && !h.box && h.area() < 0.35 * width * height)) return new int[] {x, y};
        }
        return null;
    }

    private static int clamp(int v, int a, int b) { return Math.max(a, Math.min(b, v)); }

    // ------------------------------------------------------------------ describing

    /** Everything written in it, in the app's order, itself first. */
    List<String> words(Thing t) {
        List<String> out = new ArrayList<>();
        Set<String> had = new HashSet<>();
        words(t.at, out, had, 0);
        return out;
    }

    private void words(int i, List<String> out, Set<String> had, int deep) {
        if (deep > 80 || out.size() > 60) return;
        Thing t = all.get(i);
        String l = t.label().trim();
        if (!l.isEmpty() && had.add(l)) out.add(l);
        for (int c : kids(i)) words(c, out, had, deep + 1);
    }

    /** What it's called: what's written on it, or largest in it, because a "Bestseller" or "20% off" above the name of a dish is small. Real words before the description of a picture. */
    String name(Thing t) { return t.name != null ? t.name : (t.name = called(t)); }

    private String called(Thing t) {
        if (!t.label().trim().isEmpty()) return t.label().trim();
        List<Thing> l = new ArrayList<>();
        own(t.at, l, 0);
        String n = largest(t, l);
        if (!n.isEmpty()) return n;
        l.clear();
        within(t.at, l, 0);
        // The bar around a text box, with other buttons in it: WhatsApp's "Message", and not "Emoji, GIFs and stickers", which only comes first in there.
        if (t.area() < 0.35 * width * height) for (Thing c : l) if (c.box && !c.label().trim().isEmpty()) return c.label().trim();
        return largest(t, l);
    }

    /** How something is set, and not what it's called: a phone's settings write "Off" as large as the "Bluetooth" beside it, and next time it may say "On". */
    private static final java.util.regex.Pattern STATE = java.util.regex.Pattern.compile("(?i)on|off|enabled|disabled|(?:not |dis)?connected|(?:not )?allowed|(?:not )?set|none|auto(?:matic)?|default|\\d+(?:[.,:]\\d+)*(?: ?(?:%|gb|mb|kb|am|pm|min|sec|minutes?|seconds?|hours?|days?|items?|apps?))?");

    private String largest(Thing t, List<Thing> l) {
        Thing best = null, state = null;
        double large = 0;
        for (Thing c : l) {
            if (c.box || Spot.words(Spot.plain(c.text, false)).isEmpty()) continue;
            if (STATE.matcher(c.text.trim()).matches()) { if (state == null) state = c; continue; }
            double size = letters(c) * (Spot.plain(c.text, false).indexOf('#') >= 0 ? 0.6 : 1);
            if (best == null || size > 1.25 * large) { best = c; large = size; }
        }
        if (best == null) best = state;
        t.title = best;
        return best != null ? best.text.trim() : first(l);
    }

    /** By the app's own name for it, for the words that name it, or for what it fills: apps put that name on any of the three. */
    private boolean sameId(Spot want, Thing t) {
        if (want.id.isEmpty()) return false;
        if (Spot.sameId(want.id, t.id)) return true;
        if (t.box) return false;
        name(t);
        if (t.title != null && Spot.sameId(want.id, t.title.id)) return true;
        for (int u = t.up; u >= 0; u = all.get(u).up) {
            Thing o = all.get(u);
            if (o.does() || o.scroll || o.area() > 1.8 * t.area()) return false;
            if (Spot.sameId(want.id, o.id)) return true;
        }
        return false;
    }

    private static String first(List<Thing> l) {
        for (Thing c : l) if (!c.box && !Spot.plain(c.text, true).isEmpty()) return c.text.trim();
        for (Thing c : l) if (!c.label().trim().isEmpty()) return c.label().trim();
        return "";
    }

    /** About how high its letters are, also when it goes over a few lines. */
    private static double letters(Thing t) { return Math.min(t.height(), Math.sqrt((double) t.area() / (0.4 * Math.max(1, t.text.trim().length())))); }

    /** What's in it, without the buttons in it and what's in those: they have names of their own. */
    private void own(int i, List<Thing> out, int deep) {
        if (deep > 80 || out.size() > 400) return;
        for (int c : kids(i)) if (!all.get(c).does()) { out.add(all.get(c)); own(c, out, deep + 1); }
    }

    private void within(int i, List<Thing> out, int deep) {
        if (deep > 80 || out.size() > 400) return;
        for (int c : kids(i)) { out.add(all.get(c)); within(c, out, deep + 1); }
    }

    /** The same sort of thing: the "Add" of every dish, or every row of a list. */
    private boolean alike(Thing a, Thing b) {
        if (a == b) return true;
        if (a.box != b.box || a.does() != b.does() || !a.app.equals(b.app)) return false;
        if (!a.id.isEmpty() || !b.id.isEmpty()) return a.id.equals(b.id);
        if (!a.kind.equals(b.kind)) return false;
        if (!a.label().isEmpty() || !b.label().isEmpty()) return plain(a).equals(plain(b));
        return Math.abs(a.width() - b.width()) <= 4 && Math.abs(a.height() - b.height()) <= Math.max(4, a.height() / 3);
    }

    private static String plain(Thing t) { return t.plain != null ? t.plain : (t.plain = Spot.plain(t.label(), false)); }

    private List<Thing> kin(Thing t) {
        List<Thing> l = new ArrayList<>();
        for (Thing o : all) if (o.win == t.win && alike(t, o)) { boolean had = false; for (Thing k : l) if (k.same(o)) had = true; if (!had) l.add(o); }
        return l;
    }

    /** The part of the page that's about this thing alone: up to the next one of its kind. */
    private Thing row(Thing t) {
        List<Thing> kin = kin(t);
        Thing row = t;
        for (int u = t.up; u >= 0; u = all.get(u).up) {
            Thing o = all.get(u);
            if (o.height() > 0.5 * height || o.scroll) break;
            int n = 0;
            for (Thing k : kin) if (holds(o, k)) n++;
            if (n > 1) break;
            row = o;
        }
        return row;
    }

    /** The words around it, up to the next one of its kind: the dish that this "Add" belongs to. */
    String near(Thing t) {
        Thing row = row(t);
        if (row == t) return "";
        List<String> own = words(t), out = new ArrayList<>();
        int letters = 0;
        for (String w : words(row)) {
            if (own.contains(w)) continue;
            out.add(Spot.cut(w, 80));
            if ((letters += w.length()) > 200 || out.size() >= 10) break;
        }
        return String.join(" · ", out);
    }

    /** A description of this thing for another day. x and y: where the finger was. */
    Spot spot(Thing t, int x, int y) {
        Spot s = new Spot();
        s.app = t.app;
        s.id = t.id;
        s.kind = t.kind;
        s.box = t.box;
        s.label = Spot.cut(t.box ? t.label() : name(t), 120);
        List<String> in = words(t);
        List<String> rest = new ArrayList<>();
        int letters = 0;
        for (String w : in) if (!Spot.cut(w, 120).equals(s.label) && rest.size() < 8 && letters < 160) { rest.add(Spot.cut(w, 80)); letters += w.length(); }
        s.inside = String.join(" · ", rest);
        s.near = near(t);
        s.x = (float) t.cx() / width;
        s.y = (float) t.cy() / height;
        s.w = (float) t.width() / width;
        s.h = (float) t.height() / height;
        if (t.width() > 0 && t.height() > 0) { s.px = part(x - t.left, t.width()); s.py = part(y - t.top, t.height()); }
        List<Thing> kin = kin(t);
        s.of = kin.size();
        for (int i = 0; i < kin.size(); i++) if (kin.get(i) == t || kin.get(i).same(t)) s.nth = i;
        if (!t.box) s.mark = mark(t, s, kin);
        return s;
    }

    /** When its name doesn't tell which one it is, the words around and in it that no other one has. */
    private String mark(Thing t, Spot s, List<Thing> kin) {
        List<String> others = new ArrayList<>();
        int twins = 0;
        for (Thing k : kin) if (k != t && !k.same(t) && (s.label.isEmpty() ? name(k).isEmpty() : Spot.alike(s.label, name(k)) >= 0.97)) { twins++; others.addAll(pieces(near(k) + " · " + String.join(" · ", words(k)))); }
        if (twins == 0 && !(Spot.generic(s.label) && scroller(t) != null)) return "";
        List<String> out = new ArrayList<>();
        List<Thing> in = new ArrayList<>();
        within(row(t).at, in, 0);
        int name = -1;                                                           // the largest of them is what the row is called
        double large = 0;
        for (String w : pieces(s.near + " · " + s.inside)) {
            boolean had = false;
            for (String o : others) if (Spot.alike(w, o) >= 0.9) { had = true; break; }
            if (had || out.size() >= 5) continue;
            out.add(w);
            if (Spot.passing(w)) continue;
            for (Thing c : in) if (!c.box && Spot.cut(c.label(), 80).equals(w)) { double size = c.text.isEmpty() ? 1 : letters(c); if (size > 1.25 * large) { large = size; name = out.size() - 1; } break; }
        }
        if (name > 0) out.add(0, out.remove(name));
        return String.join(" · ", out);
    }

    private static float part(int a, int of) { return Math.round(Math.max(0, Math.min(1, (float) a / of)) * 100) / 100f; }

    // ------------------------------------------------------------------ finding it again

    static final double ENOUGH = 0.66;

    /** The thing that fits this description best, or null when nothing fits well enough. */
    Found find(Spot want) {
        List<May> may = new ArrayList<>();
        int sameId = 0;
        for (Thing t : all) if (fits(want, t) && sameId(want, t)) sameId++;
        for (Thing t : all) {
            if (!fits(want, t)) continue;
            May m = new May();
            m.t = t;
            m.v = first(want, m, sameId);
            if (m.v < 0.5) continue;
            boolean had = false;
            for (int i = 0; i < may.size(); i++) if (may.get(i).t.same(t)) {      // the same place twice: the words in a button and the button
                had = true;
                May o = may.get(i);
                if (m.v > o.v + 0.001 || t.does() && !o.t.does() && m.v > o.v - 0.05) { m.v = Math.max(m.v, o.v); m.sure |= o.sure; m.same |= o.same; may.set(i, m); }
            }
            if (!had) may.add(m);
        }
        for (int i = may.size() - 1; i >= 0; i--) for (May o : may) {              // the words in a button and the button are one
            May m = may.get(i);
            if (o != m && o.t.does() && !m.t.does() && holds(o.t, m.t) && o.name.equals(m.name)) { o.v = Math.max(o.v, m.v); o.sure |= m.sure; o.same |= m.same; may.remove(i); break; }
        }
        List<String> marks = pieces(want.mark), rest = pieces(want.near + " · " + want.inside);
        May best = null, next = null;
        for (May m : may) {
            if (!marks.isEmpty() || !rest.isEmpty() && may.size() > 1) {
                List<String> now = pieces(near(m.t) + " · " + String.join(" · ", words(m.t)));
                if (!marks.isEmpty()) { if (!marked(marks, now, m)) continue; }    // one of its kind, but the one of another dish
                else m.v += 0.08 * share(rest, now);                             // its name says which one it is. What's around it changes: a chat's last message, the time
            }
            m.v += 0.04 * place(want, m.t);
            if (best == null || m.v > best.v) { next = best; best = m; } else if (next == null || m.v > next.v) next = m;
        }
        if (best == null || best.v < ENOUGH) return null;
        Found f = new Found();
        f.thing = best.t;
        f.score = best.v;
        f.sure = best.sure;
        f.same = best.same;
        f.is = best.is;
        f.was = best.was;
        // Two different names, and neither is the right one: ask. Two that are called the same: the one in the same place among them.
        if (next != null && !best.sure && next.v > best.v - 0.05 && !holds(best.t, next.t) && !holds(next.t, best.t) && !best.name.equals(next.name)) f.other = next.t;
        return f;
    }

    /** Whether this is the one that was marked by these words around it. The first of them is what it's called. */
    private static boolean marked(List<String> marks, List<String> now, May m) {
        String name = marks.get(0);
        for (String w : marks) if (!Spot.passing(w)) { name = w; break; }
        double like = 0;
        for (String n : now) { double v = Spot.alike(name, n); if (v > like) { like = v; m.is = n; } }
        if (like < 0.8) return false;
        m.was = name;
        int more = 0, there = 0;
        for (String w : marks) if (!w.equals(name) && !Spot.passing(w)) { more++; for (String n : now) if (Spot.alike(w, n) >= 0.8) { there++; break; } }
        m.sure &= like >= 0.9 && (more == 0 || there > 0);
        m.v += 0.3 * (like - 0.8) + 0.1 * share(marks, now);
        return true;
    }

    /** Only what takes touches or has words of its own. A whole list isn't called what its first row is. */
    private boolean fits(Spot want, Thing t) {
        return (t.does() || !t.label().trim().isEmpty() && !part(t)) && t.width() > 0 && t.height() > 0 && (t.box == want.box || want.x < 0 && t.box) && (want.app.isEmpty() || t.app.equals(want.app)) && t.up >= 0;
    }

    /** The words in something that takes touches belong to that, and aren't something of their own. */
    private boolean part(Thing t) {
        for (int u = t.up; u >= 0; u = all.get(u).up) if (all.get(u).does()) return all.get(u).area() < 0.35 * width * height;
        return false;
    }

    /** What apps call one of many. */
    private static final java.util.regex.Pattern ROW = java.util.regex.Pattern.compile("(?i)(?:.*[_|])?(?:rows?|items?|contacts?|chats?|conversations?|cells?|cards?|results?|messages?|users?|profile|person|name|title)(?:[_|].*)?");

    /** For the log, when something wasn't found: what comes near it, without the words on it, because those can be private. */
    String near(Spot want) {
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (Thing t : all) {
            if (t.up < 0) continue;
            boolean id = Spot.sameId(want.id, t.id);
            double l = want.label.isEmpty() ? 0 : like(want, t.box ? t.label() : name(t));
            if (!id && l < 0.6 || t.scroll) continue;
            if (n++ < 6) b.append(b.length() > 0 ? "; " : "").append(t.id.isEmpty() ? "no id" : t.id).append(' ').append(t.kind).append(t.does() ? t.box ? " box" : " button" : "").append(id ? " same id" : "").append(String.format(java.util.Locale.ROOT, " words %.2f", l));
        }
        return n == 0 ? "nothing like it among " + all.size() + " things" : n + " like it: " + b;
    }

    /** By its name and the app's name for it. */
    private double first(Spot want, May m, int sameId) {
        Thing t = m.t;
        boolean id = sameId(want, t);
        m.same = id || want.id.isEmpty();
        String name = m.name = m.is = t.box ? t.label() : name(t);
        m.was = want.label;
        if (want.label.isEmpty()) {
            if (id) return sameId == 1 ? 0.9 : 0.72 + 0.12 * place(want, t);
            if (!want.id.isEmpty()) return 0;                                    // it had a name of the app's own then, so it has one now
            if (t.box) return boxes() == 1 ? 0.7 : t.focus ? 0.69 : want.x >= 0 && place(want, t) > 0.8 ? 0.68 : 0;
            if (want.x < 0 || !name.isEmpty() || !want.kind.isEmpty() && !want.kind.equals(t.kind)) return 0;
            boolean size = Math.abs(want.w - (float) t.width() / width) < 0.04 && Math.abs(want.h - (float) t.height() / height) < 0.03;
            double p = place(want, t);
            return t.does() && size && p > 0.85 ? 0.6 + 0.15 * p : 0;
        }
        double l = like(want, name);
        // Something else is larger in it now. But a chat in which somebody only wrote that name isn't the chat with them.
        if (l < 0.9 && !t.box && t.does() && t.label().trim().isEmpty()) { List<Thing> in = new ArrayList<>(); within(t.at, in, 0); if (Spot.alike(want.label, first(in)) >= 0.97) l = 0.9; }
        // The only one the app calls so, and those words are still in it: it's just named after something else in it now.
        if (l < 0.9 && id && !t.box && sameId == 1 && want.of <= 1) for (String w : words(t)) if (Spot.alike(want.label, w) >= 0.97) { l = 0.9; break; }
        if (t.box) {                                                             // hints change: "Search for biryani", "Search for pizza"
            if (id) return 0.9;
            if (!want.id.isEmpty() && !t.id.isEmpty() && (want.x >= 0 || l < 0.9)) return 0;                 // the app says that it's another one
            if (!want.box) return l >= 0.9 ? 0.86 : 0;                           // written by hand as something to tap, and it's a text box
            return l >= 0.6 ? 0.45 + 0.45 * l : boxes() == 1 && (want.x < 0 || place(want, t) > 0.7) ? 0.7 : 0;
        }
        // In a list, only the name says which row it is. A button outside of one that the app calls the same is the same: "Continue" that says "Next" now.
        boolean alone = id && sameId == 1 && want.of <= 1 && !ROW.matcher(t.id).matches();
        m.sure = l >= 0.9 || l >= 0.6 && alone;
        if (l < 0.6) return alone && scroller(t) == null && place(want, t) > 0.85 ? 0.7 : 0;
        // The app calls it something else. After an update that can be the same thing still, but a suggestion with the same words isn't the row of that person.
        if (!m.same && (want.w > 0 ? Math.abs(want.w - (float) t.width() / width) > 0.25 || Math.abs(want.h - (float) t.height() / height) > 0.35 * want.h : ROW.matcher(want.id).matches())) return 0;
        if (want.id.isEmpty() && t.id.isEmpty()) return t.does() || t.kind.equals(want.kind) ? 0.92 * l : 0.8 * l;
        return id ? 0.05 + 0.92 * l : (want.id.isEmpty() ? 0.93 : t.does() ? 0.84 : 0.76) * l;
    }

    /** Somebody who writes a recording by hand can give a few names with | in between. */
    private static double like(Spot want, String name) {
        if (want.x >= 0 || want.label.indexOf('|') < 0) return Spot.alike(want.label, name);
        double l = 0;
        for (String w : want.label.split("\\|")) l = Math.max(l, Spot.alike(w, name));
        return l;
    }

    private int boxes() { int n = 0; for (Thing t : all) if (t.box && t.width() > 0 && t.height() > 0) n++; return n; }

    /** 1 in the same place, 0 half a screen away. */
    private double place(Spot want, Thing t) {
        if (want.x < 0) return 0.5;
        double dx = want.x - (double) t.cx() / width, dy = want.y - (double) t.cy() / height;
        return Math.max(0, 1 - 2 * Math.sqrt(dx * dx + dy * dy));
    }

    /** How much of what was there is there now, 0 to 1. */
    private static double share(List<String> then, List<String> now) {
        double all = 0, there = 0;
        for (String t : then) {
            double weight = Spot.passing(t) ? 0.3 : 1;
            all += weight;
            for (String n : now) if (Spot.alike(t, n) >= 0.8) { there += weight; break; }
        }
        return all == 0 ? 0 : there / all;
    }

    /** Without the ones that are only a price or a number. */
    private static List<String> pieces(String s) {
        List<String> out = new ArrayList<>();
        for (String w : s.split(" · ")) if (!Spot.words(Spot.plain(w, false)).isEmpty() && !out.contains(w)) out.add(w);
        return out;
    }

    // ------------------------------------------------------------------ whether it changed

    /** Different as soon as something else is on the screen, or something is in another place. */
    long print() {
        long h = front.hashCode();
        for (Thing t : all) {
            if (!t.does() && t.label().isEmpty()) continue;
            h = h * 1_000_003 + (t.text + "|" + t.other + "|" + t.on).hashCode();
            h = h * 31 + t.left / 8;
            h = h * 31 + t.top / 8;
        }
        return h;
    }

    /** How much of what was written there is still there, 0 to 1. */
    double still(Scene before) {
        Set<String> a = before.texts(), b = texts();
        if (a.isEmpty()) return b.isEmpty() ? 1 : 0;
        int n = 0;
        for (String s : a) if (b.contains(s)) n++;
        return (double) n / a.size();
    }

    Set<String> texts() {
        Set<String> s = new HashSet<>();
        for (Thing t : all) if (!t.box && !t.label().isEmpty()) s.add(t.label());
        return s;
    }

    // ------------------------------------------------------------------ something in the way

    private static final Set<String> AWAY = new HashSet<>(java.util.Arrays.asList("skip", "skip for now", "not now", "maybe later", "may be later", "no thanks", "later", "remind me later", "i ll do it later", "ill do it later",
            "close", "dismiss", "got it", "close dialog", "close popup", "close sheet", "close banner", "x", "✕", "×"));
    private static final Set<String> AWAY_ID = new HashSet<>(java.util.Arrays.asList("close", "skip", "dismiss", "close button", "btn close", "iv close", "img close", "close btn", "close icon", "ic close", "btn skip", "skip button", "popup close", "dialog close"));

    /** The button that closes an advert or a question nobody asked for, or null. */
    Thing away() {
        Thing best = null;
        for (Thing t : all) {
            if (!t.tap || t.off || t.width() <= 0 || t.height() <= 0 || t.width() > 0.7 * width && t.height() > 0.15 * height) continue;
            String l = Spot.plain(name(t), true), i = t.id.replace('_', ' ').toLowerCase(java.util.Locale.ROOT).trim(), raw = name(t).trim();
            if (!(AWAY.contains(l) || AWAY.contains(raw) || l.isEmpty() && AWAY_ID.contains(i))) continue;
            if (touch(t, 0.5f, 0.5f) == null) continue;
            if (best == null || t.win < best.win || t.win == best.win && t.area() < best.area()) best = t;
        }
        return best;
    }

    static List<Thing> none() { return Collections.emptyList(); }
}
