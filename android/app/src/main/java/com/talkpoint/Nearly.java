package com.talkpoint;

/**
 * Short commands that came out a little wrong: "crawl down" for "scroll down", "do home" for "go home". Only the few that
 * are said all day, only when the whole sentence is one of them, and only when nothing else fits.
 *
 * [feature: nearly a command] Plain Java, so it can be tested on a computer.
 */
final class Nearly {

    private static final String[] CORE = {"scroll down", "scroll up", "go home", "go back", "show numbers", "hide numbers", "number mode", "show grid", "hide grid", "recent apps", "volume up", "volume down", "take a photo", "lock phone", "quick settings", "show cursor", "pause microphone", "open notifications"};

    /** What the recognizer really wrote for these. */
    private static final String[][] HEARD = {
            {"(?:crawl|scrawl|stroll|scholl|school|skull|squirrel|troll|role|roll|call|all|scrolls|scrolled|spiral|stole|screw) (?:down|dawn|town|done)", "scroll down"},
            {"(?:crawl|scrawl|stroll|scholl|school|skull|squirrel|troll|role|roll|scrolls|scrolled|spiral|stole|screw) (?:up|app|ups)|(?:scroll|crawl|roll) (?:app|out|of|off)", "scroll up"},
            {"(?:do|dough|so|goal|cold|gold|goes|gone|go to) (?:home|hum|hom|om)|go (?:hum|hom|om|homes|whom)", "go home"},
            {"(?:do|dough|so|goal|goes|cold|gold|the) back|go (?:bag|bank|black|bak|pack|by)|cutback|go backs", "go back"},
            {"(?:shown|shows|showed|so|sure|show the|short|shore) (?:numbers?|members|number's)|show (?:number|members|remembers|lumbers)", "show numbers"},
            {"(?:hide|hides|height|high|hi|had|heights|hired|how) (?:numbers?|members)|hide (?:the number|members|remembers)", "hide numbers"},
            {"(?:number|numbers|member) (?:mode|more|mod|mood|mold|modes)", "number mode"},
    };

    private Nearly() {}

    /** The command that was meant, or null. t is the sentence in small letters without polite words. */
    static String command(String t) {
        int words = t.split(" ").length;
        if (words < 2 || words > 3) return null;
        for (String[] h : HEARD) if (t.matches(h[0])) return h[1].equals(t) ? null : h[1];
        String best = null;
        double top = 0.84;
        for (String c : CORE) {
            if (c.equals(t)) return null;
            double v = Fuzzy.ratio(c, t);
            // The last word carries the meaning: "scroll town" may be "down", never "up".
            String a = c.substring(c.lastIndexOf(' ') + 1), b = t.substring(t.lastIndexOf(' ') + 1);
            if (v >= top && Fuzzy.ratio(a, b) >= 0.6) { top = v; best = c; }
        }
        return best;
    }
}
