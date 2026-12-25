package com.talkpoint;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What people say to make the page bigger or smaller: "zoom in", "zoom out a lot", "zoom in on the top left", "zoom in on number 5".
 * Plain Java, so it can be tested on a computer. OneShot asks it. [feature: zoom]
 */
final class ZoomSay {

    private ZoomSay() {}

    private static Pattern p(String s) { return Pattern.compile(s); }

    private static final String THING = "(?:it|this|that|here|(?:the |this |that |my )?(?:screen|page|picture|photo|image|map|pic|website|document|pdf|video|camera|view))";
    private static final String BIT = "(?:just )?(?:a |by a )?(?:little|tiny|small|wee)? ?(?:bit|little|touch)(?: bit)?(?: more)?|slightly|(?:a )?little more";
    private static final String LOT = "(?:a |by a )?(?:whole )?lot(?: more)?|much(?: more| closer)?|way (?:in|more)|really (?:close|far)|heavily|properly";
    private static final String ALL = "all the way(?: in| out)?|fully|completely|(?:to )?(?:the )?(?:max|maximum|minimum|full)|as (?:far|much|close) as (?:possible|you can|it goes)|full";
    private static final String TIMES = "(once|twice|thrice|two times|three times|four times|five times|\\d times|(?:by )?(?:two|three|four|five|[2-8]) ?(?:x|times)|double)";
    private static final String MORE = "(?:some )?more|again|once more|one more time|further|closer|even more|now|please";
    private static final String MUCH = "(?: (?:(" + BIT + ")|(" + LOT + ")|(" + ALL + ")|" + TIMES + "|" + MORE + "))?";
    private static final String END = "(?: (?:please|now|for me|karo|kar do|kijiye|karna))*";

    private static final Pattern ZOOM = p("^(?:can you |just |please )*(?:zoom|zooming|zoomed|zum|pinch(?: to zoom)?)(?: " + THING + ")? ?(in|inn|into|inside|out|outside|outwards?|closer|back)?" + MUCH
            + "(?: ?((?:on|onto|to|at|into|in|near|towards?|over|of)(?: to)?)? (.+?))??" + MUCH + END + "$");
    private static final Pattern RESET = p("^(?:reset (?:the )?zoom(?: level)?|zoom (?:reset|normal|to normal|back to normal|default|to (?:100|a hundred|hundred)(?: percent)?|100 percent|to fit|off)|un ?zoom(?: it)?|undo (?:the )?zoom|(?:go |take it |back )?(?:back )?to (?:the )?(?:normal|original|actual) size"
            + "|(?:normal|original|actual|default) (?:size|zoom)|fit (?:it |the page |the picture )?(?:to |on )?(?:the )?(?:screen|width|page)|show (?:me )?the whole (?:page|picture|photo|image|map)(?: again)?|zoom (?:hatao|hata do|band karo))" + END + "$");
    private static final Pattern BIGGER = p("^(?:(?:enlarge|magnify|blow up)(?: " + THING + ")?|(?:make|get) " + THING + " (" + BIT + ")? ?(?:bigger|larger|closer)" + MUCH + "|(?:ise |isko |isse )?(?:thoda |zara )?(?:aur )?(?:bada|bara|badaa) (?:karo|kar do|kijiye)|(?:thoda |zara )?(?:aur )?zoom (?:karo|kar do|kijiye|in karo|in kar do))" + END + "$");
    private static final Pattern SMALLER = p("^(?:make " + THING + " (" + BIT + ")? ?(?:smaller|tinier)" + MUCH + "|(?:ise |isko |isse )?(?:thoda |zara )?(?:aur )?(?:chota|chhota|chotta) (?:karo|kar do|kijiye)|zoom (?:kam|out) (?:karo|kar do|kijiye))" + END + "$");

    /** Places on the screen, by their usual names. */
    private static final Pattern PLACE = p("^(?:the )?(?:(top|upper|bottom|lower|middle|centre|center) ?)?(left|right|centre|center|middle)?(?: (?:hand )?(?:side|corner|part|half|area|edge|of (?:the )?(?:screen|page|picture|photo|image|map)))*$|^(?:the )?(top|bottom|middle|centre|center)(?: (?:side|part|half|of (?:the )?(?:screen|page|picture|photo|image|map)))*$");

    /** t: the sentence, normalized. The request has app in, out or reset, end bit, lot, all or "", n how many times, text where. */
    static OneShot parse(String t) {
        if (t.indexOf("zoom") < 0 && t.indexOf("zum") < 0 && !t.matches(".*(?:pinch|size|enlarge|magnify|blow up|bigger|larger|closer|smaller|tinier|bada|bara|chota|chhota|chotta|fit |whole ).*")) return null;
        if (RESET.matcher(t).matches()) return make("reset", "", 1, "");
        Matcher m = BIGGER.matcher(t);
        if (m.matches()) return make("in", t.matches(".*\\b(?:bit|little|thoda|zara|slightly)\\b.*") ? "bit" : t.matches(".*\\blot\\b.*") ? "lot" : "", 1, "");
        m = SMALLER.matcher(t);
        if (m.matches()) return make("out", t.matches(".*\\b(?:bit|little|thoda|zara|slightly)\\b.*") ? "bit" : t.matches(".*\\blot\\b.*") ? "lot" : "", 1, "");
        m = ZOOM.matcher(t);
        if (!m.matches()) return null;
        String way = m.group(1) == null ? "in" : m.group(1), where = m.group(7) == null ? "" : m.group(7).trim();
        boolean out = way.startsWith("out") || way.equals("back") || m.group(1) == null && t.contains("all the way out");
        if (t.startsWith("pinch") && m.group(1) == null || !where.isEmpty() && m.group(1) == null && m.group(6) == null && !where.matches(THING)) return null;      // "zoom lenses"
        String much = "";
        int n = 1;
        for (int g : new int[] {2, 8}) {
            if (m.group(g) != null) much = "bit";
            else if (m.group(g + 1) != null) much = "lot";
            else if (m.group(g + 2) != null) much = "all";
            if (m.group(g + 3) != null) n = times(m.group(g + 3));
        }
        if (where.matches("(?:out|in|back|more|again|up|down|karo|and|then|or|but|with|by|for|from|a|an|the|to|on|at)(?: .*)?") && !where.matches("the .+")) return null;       // half a sentence, or something else
        if (where.matches("(?:meeting|meetings|call|calls|class|classes|link|app|session|account|lecture|chat|background|id|room|webinar|invite|lens|level|video call)(?: .*)?|.*\\b(?:meeting|zoom|call|class|link)\\b.*")) return null;      // the app of that name
        return make(out ? "out" : "in", much, n, where.matches(THING) || where.matches("(?:the )?(?:middle|centre|center)(?: of (?:the )?.+)?") ? "" : where);
    }

    private static OneShot make(String way, String much, int n, String where) {
        OneShot o = new OneShot(OneShot.Kind.ZOOM);
        o.app = way; o.end = much; o.text = where;
        if (n > 1) o.n = n;
        return o;
    }

    private static int times(String s) {
        if (s.startsWith("once")) return 1;
        if (s.matches(".*(?:twice|two|2|double).*")) return 2;
        if (s.matches(".*(?:thrice|three|3).*")) return 3;
        if (s.matches(".*(?:four|4).*")) return 4;
        if (s.matches(".*(?:five|5).*")) return 5;
        Matcher m = p("\\d").matcher(s);
        return m.find() ? Math.max(1, Math.min(6, Integer.parseInt(m.group()))) : 1;
    }

    /** "Zoom in on…": where is still to come. */
    static boolean unfinished(String t) { return t.matches("(?:zoom|zooming)(?: in| out)?(?: closer)? (?:on|onto|to|at|into|near|towards?|on the|to the|at the|into the|by|by a|a|all|all the)") || t.matches("make (?:it|this|that|the (?:picture|photo|map|page|image)) (?:a bit|a little|much|a lot)"); }

    /** Where on the screen that is, from 0 to 1 in both directions, or null when it's no such place. */
    static float[] place(String where) {
        String t = where.trim();
        if (t.isEmpty()) return new float[] {0.5f, 0.5f};
        if (!PLACE.matcher(t).matches() || !t.matches(".*\\b(?:top|upper|bottom|lower|left|right|middle|centre|center)\\b.*")) return null;
        float x = t.matches(".*\\bleft\\b.*") ? 0.18f : t.matches(".*\\bright\\b.*") ? 0.82f : 0.5f, y = t.matches(".*\\b(?:top|upper)\\b.*") ? 0.18f : t.matches(".*\\b(?:bottom|lower)\\b.*") ? 0.82f : 0.5f;
        return new float[] {x, y};
    }

    /** What it's about to do, in words. */
    static String plain(OneShot o) {
        if (o.app.equals("reset")) return "Zoom back to the normal size";
        return "Zoom " + o.app + (o.end.equals("bit") ? " a little" : o.end.equals("lot") ? " a lot" : o.end.equals("all") ? " all the way" : "") + (o.n > 1 ? " " + o.n + " times" : "") + (o.text.isEmpty() ? "" : " on " + o.text);
    }

    /** Just after zooming: "more", "too much", "all the way". The whole sentence that's meant, or null. */
    static String more(String t, String way) {
        String back = way.equals("in") ? "out" : "in";
        if (t.matches("(?:(?:a )?(?:little|bit|lot) (?:bit )?)?(?:more|further|closer)|(?:some|even|one) more|again|once more|keep going|go on|aur|thoda aur|bigger|" + (way.equals("in") ? "nearer" : "smaller"))) return "zoom " + way + (t.matches(".*\\b(?:little|bit|thoda)\\b.*") ? " a bit" : t.matches(".*\\blot\\b.*") ? " a lot" : "");
        if (t.matches("all the way|fully|completely|to the max|full")) return "zoom " + way + " all the way";
        if (t.matches("(?:that's |it's |that is )?(?:a bit |a little |way )?too (?:much|close|far|big|small)|(?:a (?:bit|little) )?less|back a (?:bit|little)|(?:a (?:bit|little) )?(?:back|smaller)|not (?:so|that) (?:much|close|far)|thoda kam")) return "zoom " + back + " a bit";
        return null;
    }
}
