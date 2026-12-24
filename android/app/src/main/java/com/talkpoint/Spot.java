package com.talkpoint;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One thing on a screen, described well enough to find it again another day: what it's called, the app's own name for it, the
 * words around it that tell it from others like it ("Add", in the row with "Masala dosa"), and where it was.
 *
 * [feature: record action] Plain Java, so it can be tested on a computer.
 */
final class Spot {

    String app = "";              // the app it's in
    String id = "";               // the app's own name for it, or a few of them with | in between
    String label = "";            // what it's called, or the first words in it
    String inside = "";           // the other words in it
    String near = "";             // the words around it, up to the next one of its kind
    String mark = "";             // those of them that tell it from the others called the same: the dish that this "Add" belongs to
    String kind = "";             // Button, ImageView…
    float x = -1, y = -1;         // its middle, as a share of the screen
    float w, h;                   // its size, as a share of the screen
    float px = 0.5f, py = 0.5f;   // where on it the finger was
    int nth, of = 1;              // the how-manieth of its kind on that screen, counting from 0, and of how many
    boolean box;                  // a text box
    int on = -1;                  // for something that's on or off: how it was left, 1 or 0

    // ------------------------------------------------------------------ words

    /** Small letters, digits and nothing else, in any script. Prices and counts change from day to day, so numbers become #. */
    static String plain(String s, boolean numbers) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            int t = Character.getType(c);
            boolean mark = t == Character.NON_SPACING_MARK || t == Character.COMBINING_SPACING_MARK;      // the vowel signs of Hindi or Tamil
            if (Character.isDigit(c)) {
                if (numbers) b.appendCodePoint(c);
                else if (b.length() == 0 || b.charAt(b.length() - 1) != '#') b.append('#');
            } else if (Character.isLetter(c) || mark) b.appendCodePoint(Character.toLowerCase(c));
            else if (c == '\'' || c == '’') continue;
            else if ((c == '.' || c == ',') && b.length() > 0 && isNumber(b.charAt(b.length() - 1)) && i < s.length() && Character.isDigit(s.charAt(i))) { if (numbers) b.append('.'); }
            else if (b.length() > 0 && b.charAt(b.length() - 1) != ' ') b.append(' ');
        }
        return b.toString().trim();
    }

    private static boolean isNumber(char c) { return c == '#' || Character.isDigit(c); }

    /** 0 to 1: how well what something is called now fits what it was called then. "View cart, 2 items" fits "View cart, 1 item". */
    static double alike(String then, String now) {
        String a = plain(then, true), b = plain(now, true);
        if (a.isEmpty() || b.isEmpty()) return then != null && now != null && !then.trim().isEmpty() && then.trim().equals(now.trim()) ? 1 : 0;       // "+", "×", or a picture out of a font
        if (a.equals(b)) return 1;
        String x = plain(then, false), y = plain(now, false);
        if (x.equals(y)) return x.equals("#") ? 0.3 : 0.97;                       // only a number, and another one
        double best = 0;
        String s = x.length() <= y.length() ? x : y, l = x.length() <= y.length() ? y : x;
        if ((" " + l + " ").contains(" " + s + " ") && s.length() >= 2 && !s.equals("#")) best = 0.92 - (l.startsWith(s) ? 0.2 : 0.27) * (1 - (double) s.length() / l.length());
        Set<String> p = words(x), q = words(y);
        if (p.size() + q.size() > 0) {
            int both = 0;
            for (String w : p) if (q.contains(w)) both++;
            best = Math.max(best, 0.95 * 2 * both / (p.size() + q.size()));
        }
        // A letter or two can differ ("item" and "items"), but "Add" and "Added", or "Like" and "Unlike", are two things.
        double r = Fuzzy.ratio(x, y);
        if (r >= 0.75 && Math.min(x.length(), y.length()) >= 6) best = Math.max(best, 0.95 * r);
        return best;
    }

    static Set<String> words(String plain) {
        Set<String> out = new HashSet<>();
        for (String w : plain.split(" ")) if (!w.isEmpty() && !w.equals("#")) out.add(w);
        return out;
    }

    /** "com.whatsapp:id/send" as "send". */
    static String shortId(String id) { return id == null ? "" : id.substring(id.lastIndexOf('/') + 1); }

    static boolean sameId(String wanted, String id) {
        if (wanted.isEmpty() || id.isEmpty()) return false;
        for (String w : wanted.split("\\|")) if (w.equals(id)) return true;
        return false;
    }

    private static final java.util.regex.Pattern DOES = java.util.regex.Pattern.compile("(?:add|remove|delete|edit|change|more|more options|options|menu|(?:un)?follow(?:ing)?|(?:un)?like|love|saved?|share|reply|comments?|details|open|show|select|choose|pick|buy|order|reorder|repeat|book|cart|play|pause|resume|download|install|update|get|call|message|chat|text|"
            + "(?:video|voice|audio) call|directions|website|join|connect|(?:un)?subscribe|invite|request|accept|confirm|decline|ignore|apply|claim|redeem|use|rate|review|track|cancel|done|ok|okay|yes|no|next|continue|customi[sz]e|qty|quantity|increase|decrease|plus|minus|expand|collapse|check|checkbox|on|off|switch|toggle|button|image|icon|photo|picture|profile|avatar|close|clear|remind me|pin|mute|like button|"
            + "(?:view|see|show|read|load) (?:all|more|less|details|menu)|(?:buy|order|book|play|use|watch|shop|call|pay|get|try|join|apply|start) now|(?:order|buy|play|watch) again|repeat order|add (?:to (?:cart|bag|basket|wish ?list|favou?rites|play ?list|queue|list)|item|items|one|more|new|friend)|(?:increase|decrease) quantity|track order|select all)(?: #)?");

    /** It says what it does, but not to what: "Add", "Follow", "+", or a picture without a word. */
    static boolean generic(String label) { String l = plain(label, false); return words(l).isEmpty() || DOES.matcher(l).matches(); }

    private static final java.util.regex.Pattern PASSING = java.util.regex.Pattern.compile("best ?sellers?|must try|new|trending|(?:most )?popular|recommended|sponsored|ad|promoted|(?:pure |non )?veg|vegetarian|spicy|chefs? specials?|limited.*|(?:in|out of) stock|sold out|(?:un)?available|free delivery|(?:special )?offers?|deals?(?: of the day)?|hot|top rated|highly reordered|"
            + "customi[sz]able|egg|live|online|offline|active(?: now)?|typing|yesterday|today|just now|now|am|pm|verified|pinned|muted|unread|photo|video|sticker|gif|you|sale|combo|featured|premium|express|assured|prime|plus|gold|loading|read more|see more|more|fast delivery|closed|opens? (?:now|soon)|closes soon");

    /** It comes and goes, so it doesn't say which one something is: "Bestseller", "20% off", "Yesterday". */
    static boolean passing(String piece) { String p = plain(piece, false); return p.indexOf('#') >= 0 || PASSING.matcher(p).matches(); }

    /** For people: “Add”, “the menu button”, “the text box”. */
    String called() {
        if (!label.isEmpty()) return "“" + cut(x < 0 ? label.replaceAll("\\|.*", "") : label, 40) + "”";
        String n = id.replaceAll("\\|.*", "").replace('_', ' ').trim();
        if (box) return "the text box";
        if (!n.isEmpty() && n.length() <= 24 && n.matches("[a-z ]+")) return "“" + n + "”";
        return !near.isEmpty() ? "the button next to “" + cut(near, 30) + "”" : "that spot";
    }

    /** What it's next to, when its own name doesn't tell which one it is. */
    String beside() { return cut((!mark.isEmpty() ? mark : of > 1 && !label.isEmpty() ? near : "").replaceAll(" · .*", ""), 40); }

    static String cut(String s, int most) {
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() <= most ? s : s.substring(0, most - 1).trim() + "…";
    }

    // ------------------------------------------------------------------ as text

    void write(Map<String, String> to) {
        put(to, "app", app);
        put(to, "id", id);
        put(to, "label", label);
        put(to, "inside", inside);
        put(to, "near", near);
        put(to, "mark", mark);
        put(to, "kind", kind);
        if (x >= 0) put(to, "at", num(x) + " " + num(y));
        if (w > 0) put(to, "size", num(w) + " " + num(h));
        if (px != 0.5f || py != 0.5f) put(to, "finger", num(px) + " " + num(py));
        if (of > 1) put(to, "nth", nth + " " + of);
        if (box) put(to, "box", "1");
        if (on >= 0) put(to, "on", String.valueOf(on));
    }

    static Spot read(Map<String, String> m) {
        Spot s = new Spot();
        s.app = get(m, "app");
        s.id = get(m, "id");
        s.label = get(m, "label");
        s.inside = get(m, "inside");
        s.near = get(m, "near");
        s.mark = get(m, "mark");
        s.kind = get(m, "kind");
        float[] v = two(m, "at");
        if (v != null) { s.x = v[0]; s.y = v[1]; }
        if ((v = two(m, "size")) != null) { s.w = v[0]; s.h = v[1]; }
        if ((v = two(m, "finger")) != null) { s.px = v[0]; s.py = v[1]; }
        if ((v = two(m, "nth")) != null) { s.nth = Math.round(v[0]); s.of = Math.max(1, Math.round(v[1])); }
        s.box = get(m, "box").equals("1");
        s.on = get(m, "on").equals("1") ? 1 : get(m, "on").equals("0") ? 0 : -1;
        return s;
    }

    static void put(Map<String, String> to, String k, String v) { if (v != null && !v.isEmpty()) to.put(k, v); }
    static String get(Map<String, String> m, String k) { String v = m.get(k); return v == null ? "" : v; }
    static String num(float v) { return String.format(Locale.ROOT, "%.3f", v).replaceAll("0+$", "").replaceAll("\\.$", ""); }

    static float[] two(Map<String, String> m, String k) {
        String[] p = get(m, k).trim().split(" ");
        if (p.length != 2) return null;
        try {
            float a = Float.parseFloat(p[0]), b = Float.parseFloat(p[1]);
            return Float.isNaN(a) || Float.isNaN(b) || Float.isInfinite(a) || Float.isInfinite(b) ? null : new float[] {a, b};
        } catch (NumberFormatException e) { return null; }
    }

    @Override public String toString() {
        Map<String, String> m = new LinkedHashMap<>();
        write(m);
        List<String> l = new ArrayList<>();
        for (Map.Entry<String, String> e : m.entrySet()) l.add(e.getKey() + "=" + e.getValue());
        return String.join(", ", l);
    }
}
