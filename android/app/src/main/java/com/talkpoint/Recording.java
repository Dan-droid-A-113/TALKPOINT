package com.talkpoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Something the person did once, step by step, with a name, so that it can be done again. As text it has one line for each
 * step, which people can read and even write themselves.
 *
 * [feature: record action] Plain Java, so it can be tested on a computer.
 */
final class Recording {

    enum Do { OPEN, TAP, HOLD, DOUBLE, SCROLL, SWIPE, TYPE, ENTER, BACK, HOME, SHADE, CLOSE, SAY, HAND }

    static final class Step {
        final Do what;
        Spot spot;                       // what was touched or written in
        String app = "", called = "";    // the app that was opened, and its name for people
        String text = "";                // what was written or said, or why it has to be done by hand
        String way = "";                 // scrolling: up, down, left, right. The enter key: "send" when what was typed went off with it
        int n = 1;                       // how many times in a row
        float[] path;                    // a swipe: x and y of each point, as shares of the screen
        int ms;                          // how long the finger was down
        int gap;                         // how long after the step before, in ms
        boolean fresh;                   // the app is opened at its first page, not where it was left
        boolean maybe;                   // not needed when it isn't there

        Step(Do w) { what = w; }

        @Override public String toString() { return line(this).replace('\t', ' '); }
    }

    static final String HEAD = "talkpoint-recording 1";
    static final int MOST = 300;

    String name = "";
    long made;                           // clock time
    boolean asks = true;                 // before it orders or pays
    final List<Step> steps = new ArrayList<>();

    // ------------------------------------------------------------------ for people

    /** "Tap “Add”, next to Masala dosa" */
    static String say(Step s) {
        switch (s.what) {
            case OPEN: return "Open " + (s.called.isEmpty() ? s.app : s.called);
            case TAP: return (s.spot != null && s.spot.on >= 0 ? s.spot.on == 1 ? "Switch on " : "Switch off " : "Tap ") + spot(s);
            case HOLD: return "Hold " + spot(s);
            case DOUBLE: return "Double tap " + spot(s);
            case SCROLL: return "Scroll " + s.way + (s.n > 1 ? ", " + s.n + " times" : "");
            case SWIPE: return "Swipe";
            case TYPE: return "Type “" + Spot.cut(s.text, 60) + "”";
            case ENTER: return s.way.equals("send") ? "Press enter to send it" : "Press enter";
            case BACK: return s.n > 1 && s.text.isEmpty() ? "Go back " + s.n + " times" : "Go back";
            case HOME: return "Go home";
            case SHADE: return "Open the notifications";
            case CLOSE: return "Close " + (s.called.isEmpty() ? s.app : s.called);
            case SAY: return "Do “" + Spot.cut(s.text, 60) + "”";
            case HAND: return "Your turn: " + s.text;
            default: return s.what.toString();
        }
    }

    private static String spot(Step s) {
        if (s.spot == null) return "that spot";
        return s.spot.called() + (s.spot.beside().isEmpty() ? "" : ", next to " + s.spot.beside());
    }

    /** "6 steps in WhatsApp" */
    String size() {
        List<String> apps = new ArrayList<>();
        for (Step s : steps) if (s.what == Do.OPEN && !s.called.isEmpty() && !apps.contains(s.called)) apps.add(s.called);
        return steps.size() + (steps.size() == 1 ? " step" : " steps") + (apps.isEmpty() ? "" : " in " + (apps.size() > 2 ? apps.get(0) + " and " + (apps.size() - 1) + " more apps" : String.join(" and ", apps)));
    }

    // ------------------------------------------------------------------ what a button would do

    private static final java.util.regex.Pattern MONEY = java.util.regex.Pattern.compile("(?:.*\\b)?(?:pay|pay now|pay (?:rs|inr|#|using|with|via|by)\\b.*|slide to (?:pay|order|book|confirm)|swipe to (?:pay|order|book|confirm)|click to pay|tap to pay|place (?:your |my |the )?order|"
            + "order now|confirm (?:and pay|order|booking|payment|purchase|ride|pickup)|buy now|buy|purchase|1 ?tap buy|one tap buy|book now|book (?:ride|cab|auto|bike|uber|ola)(?: .*)?|request (?:uber|ride)(?: .*)?|make payment|complete (?:order|purchase|payment)|subscribe|recharge now|send money|transfer now|donate(?: now)?|add money|place bid)(?:\\b.*)?");
    private static final java.util.regex.Pattern NOT_YET = java.util.regex.Pattern.compile("(?:.*\\b)?(?:proceed|continue|go) to (?:pay|payment|buy|checkout|check out)\\b.*|.*\\bpay (?:later|on delivery|at|options?|methods?)\\b.*|(?:choose|select|change|add|view|see)\\b.*|.*\\b(?:buy again|order again|buy it again|reorder)\\b.*");
    private static final java.util.regex.Pattern SEND = java.util.regex.Pattern.compile("send|send (?:message|sms|text|now|reply|email|mail|photo|image|file|location|.* messages?)|post|publish|tweet|reply|submit|share now|send your current location|comment");
    private static final java.util.regex.Pattern CALL = java.util.regex.Pattern.compile("(?:.*\\b)?(?:call|voice call|video call|audio call|start call|call now|dial|place call|call on whatsapp)(?: .*)?");

    /** "money", "send" or "call" when pressing this does something that can't be taken back, or "". */
    static String reaches(String label, String id) {
        String l = Spot.plain(label, false).replace("₹", ""), i = id == null ? "" : id.toLowerCase(Locale.ROOT);
        int words = l.isEmpty() ? 0 : l.split(" ").length;
        if (words <= 12 && words > 0 && MONEY.matcher(l).matches() && !NOT_YET.matcher(l).matches()) return "money";
        if (i.matches("(?:.*_)?(?:place_order|pay_now|btn_pay|pay_button|buy_now|confirm_order)(?:_.*)?")) return "money";
        if (words <= 5 && SEND.matcher(l).matches() || i.matches("send|send_message_button|send_button|send_message_button_container|fab_send|btn_send|send_btn|post_button")) return "send";
        if (words > 0 && words <= 4 && CALL.matcher(l).matches() && !l.matches(".*\\b(?:calls|history|log|recent|missed|settings?|forwarding)\\b.*") || i.matches("(?:voice_call|video_call|audio_call|dialpad_floating_action_button|call_button|btn_call)")) return "call";
        return "";
    }

    private static final java.util.regex.Pattern FINDS = java.util.regex.Pattern.compile("(?:.* )?(?:search|find|query|url|web address|look up|look for)(?: .*)?");
    private static final java.util.regex.Pattern WRITES = java.util.regex.Pattern.compile("(?:.* )?(?:messages?|reply|replies|comments?|chat|say something|sms|text message|imessage|caption|post|tweet)(?: .*)?");

    /** A box to look for something with: enter only searches there. */
    static boolean finds(Spot box) { return box != null && (FINDS.matcher(Spot.plain(box.label, true)).matches() || FINDS.matcher(Spot.plain(box.id.replace('_', ' ').replace('|', ' '), true)).matches()); }

    /** A box for something that goes to other people: enter may send it. */
    static boolean writes(Spot box) { return box != null && !finds(box) && (WRITES.matcher(Spot.plain(box.label, true)).matches() || WRITES.matcher(Spot.plain(box.id.replace('_', ' ').replace('|', ' '), true)).matches()); }

    // ------------------------------------------------------------------ as text

    private static String esc(String s) { return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", ""); }

    private static String un(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 == s.length()) { b.append(c); continue; }
            char n = s.charAt(++i);
            b.append(n == 't' ? '\t' : n == 'n' ? '\n' : n);
        }
        return b.toString();
    }

    static String line(Step s) {
        Map<String, String> m = new LinkedHashMap<>();
        if (s.spot != null) s.spot.write(m);
        if (!s.app.isEmpty()) m.put("app", s.app);
        Spot.put(m, "called", s.called);
        Spot.put(m, "text", s.text);
        Spot.put(m, "way", s.way);
        if (s.n != 1) m.put("n", String.valueOf(s.n));
        if (s.path != null) {
            StringBuilder b = new StringBuilder();
            for (float v : s.path) b.append(b.length() > 0 ? " " : "").append(Spot.num(v));
            m.put("path", b.toString());
        }
        if (s.ms > 0) m.put("ms", String.valueOf(s.ms));
        if (s.gap > 0) m.put("gap", String.valueOf(s.gap));
        if (s.fresh) m.put("fresh", "1");
        if (s.maybe) m.put("maybe", "1");
        StringBuilder b = new StringBuilder(s.what.toString().toLowerCase(Locale.ROOT));
        for (Map.Entry<String, String> e : m.entrySet()) b.append('\t').append(e.getKey()).append('=').append(esc(e.getValue()));
        return b.toString();
    }

    private static final String BROKEN = "That recording is damaged";

    static Step step(String line) {
        String[] w = line.split("\t+|(?<=^[a-zA-Z]{2,8}) +(?=[a-z]+=)", -1);        // tabs, or a space after the first word for somebody writing it by hand
        Step s;
        try { s = new Step(Do.valueOf(w[0].trim().toUpperCase(Locale.ROOT))); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("“" + Spot.cut(w[0], 20) + "” isn't a step I know"); }
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 1; i < w.length; i++) {
            if (w[i].trim().isEmpty()) continue;
            int eq = w[i].indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException(BROKEN);
            m.put(w[i].substring(0, eq).trim(), un(w[i].substring(eq + 1)));
        }
        switch (s.what) {
            case TAP: case HOLD: case DOUBLE: case TYPE: s.spot = Spot.read(m); break;
            case SCROLL: if (m.containsKey("at")) s.spot = Spot.read(m); break;
            default: s.app = Spot.get(m, "app");
        }
        s.called = Spot.get(m, "called");
        s.text = Spot.get(m, "text");
        s.way = Spot.get(m, "way");
        s.n = Math.max(1, Math.min(99, number(m, "n", 1)));
        s.ms = Math.max(0, Math.min(10_000, number(m, "ms", 0)));
        s.gap = Math.max(0, number(m, "gap", 0));
        s.fresh = Spot.get(m, "fresh").equals("1");
        s.maybe = Spot.get(m, "maybe").equals("1");
        if (m.containsKey("path")) {
            String[] p = m.get("path").trim().split(" +");
            if (p.length < 4 || p.length % 2 != 0 || p.length > 200) throw new IllegalArgumentException(BROKEN);
            s.path = new float[p.length];
            try { for (int i = 0; i < p.length; i++) s.path[i] = Math.max(0, Math.min(1, Float.parseFloat(p[i]))); }
            catch (NumberFormatException e) { throw new IllegalArgumentException(BROKEN); }
        }
        if (s.what == Do.SWIPE && s.path == null || (s.what == Do.OPEN || s.what == Do.CLOSE) && !s.app.matches("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")
                || s.what == Do.SCROLL && !s.way.matches("up|down|left|right") || s.what == Do.SAY && s.text.trim().isEmpty()) throw new IllegalArgumentException(BROKEN);
        if (s.spot != null && s.what != Do.SCROLL && s.spot.id.isEmpty() && s.spot.label.isEmpty() && s.spot.x < 0 && !s.spot.box) throw new IllegalArgumentException(BROKEN);
        return s;
    }

    private static int number(Map<String, String> m, String k, int other) {
        try { return m.containsKey(k) ? Integer.parseInt(m.get(k).trim()) : other; } catch (NumberFormatException e) { return other; }
    }

    String write() {
        StringBuilder b = new StringBuilder(HEAD).append('\n').append("name\t").append(esc(name)).append('\n');
        if (made > 0) b.append("made\t").append(made).append('\n');
        if (!asks) b.append("asks\t0\n");
        for (Step s : steps) b.append(line(s)).append('\n');
        return b.append("end\n").toString();
    }

    /** Throws IllegalArgumentException, with words for the person, when this isn't a whole recording. */
    static Recording read(String text) {
        String[] l = text.replace("\uFEFF", "").replace("\r", "").split("\n");
        int i = 0;
        while (i < l.length && l[i].trim().isEmpty()) i++;
        if (i >= l.length || !l[i].trim().equals(HEAD)) throw new IllegalArgumentException("That isn't a Talkpoint recording");
        Recording r = new Recording();
        boolean whole = false;
        for (i++; i < l.length; i++) {
            String s = l[i];
            if (s.trim().isEmpty() || s.trim().startsWith("#")) continue;
            if (s.trim().equals("end")) { whole = true; break; }
            if (s.matches("name[\t ].*")) { r.name = Spot.cut(un(s.substring(5)), 60); continue; }
            if (s.matches("made[\t ].*")) { try { r.made = Long.parseLong(s.substring(5).trim()); } catch (NumberFormatException ignored) {} continue; }
            if (s.matches("asks[\t ].*")) { r.asks = !s.substring(5).trim().equals("0"); continue; }
            if (r.steps.size() >= MOST) throw new IllegalArgumentException("That recording is too long");
            r.steps.add(step(s));
        }
        if (!whole) throw new IllegalArgumentException("That recording is cut off. Part of it is missing");
        if (r.steps.isEmpty()) throw new IllegalArgumentException("That recording has no steps");
        if (key(r.name).isEmpty()) throw new IllegalArgumentException("That recording has no name");
        return r;
    }

    // ------------------------------------------------------------------ names

    /** The name as it's kept and compared: small letters, one space, no "the" in front. */
    static String key(String name) { return Spot.plain(name, true).replaceFirst("^(?:the|my|a|an) (?=.)", ""); }

    /** Which of these was meant, or null. sure: only when it's said as it is, for a name on its own without "commit". */
    static String which(String said, Iterable<String> names, boolean sure) {
        String s = key(said);
        if (s.isEmpty()) return null;
        String best = null;
        double top = 0, second = 0;
        for (String n : names) {
            String k = key(n);
            double v = k.equals(s) ? 1 : k.replace(" ", "").equals(s.replace(" ", "")) ? 0.98 : sure ? 0 : like(s, k);
            if (v > top) { second = top; top = v; best = n; } else second = Math.max(second, v);
        }
        return top >= (sure ? 0.98 : 0.76) && (top >= 0.98 || top - second > 0.04) ? best : null;         // two that fit alike: better none than the wrong one
    }

    /** Names are heard a little differently each time: "greet google" for "greet gokul". But "evening routine" isn't "morning routine". */
    private static double like(String a, String b) {
        if (Math.min(a.length(), b.length()) < 4) return 0;
        double v = near(a, b);
        String[] p = a.split(" "), q = b.split(" ");
        if (p.length == q.length) for (int i = 0; i < p.length; i++) if (near(p[i], q[i]) < 0.6) v = 0;
        // A word too many or too few: "the usual order" for "the usual".
        String s = a.length() < b.length() ? a : b, l = a.length() < b.length() ? b : a;
        if ((" " + l + " ").contains(" " + s + " ")) v = Math.max(v, 0.78 + 0.1 * s.length() / l.length());
        return v;
    }

    /** By letters or by sound, whichever is closer. */
    private static double near(String a, String b) {
        String x = Names.sound(a), y = Names.sound(b);
        return Math.max(Fuzzy.ratio(a, b), x.isEmpty() || y.isEmpty() ? 0 : Fuzzy.ratio(x, y));
    }
}
