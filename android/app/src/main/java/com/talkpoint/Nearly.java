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
            {"take (?:a |the )?(?:green|cream|screen|spring|clean) ?(?:shot|short|shirt|chart|shop)", "take a screenshot"},
            {"(?:necks?|nex|nets?|nest) (?:reels?|real|rail|riel|wheel|deal)|next deal", "next reel"},
    };

    /**
     * By how they sound: "throll down", "white left". Only harmless ones, never anything that calls, sends or deletes. The microphone of a phone call
     * loses the hissing sounds while something plays, so there "s", "sh" and "f" at the beginning of a word may be missing. [feature: media filter]
     */
    private static final String[] BY_EAR = {"scroll down", "scroll up", "go home", "go back", "show numbers", "hide numbers", "number mode", "show grid", "hide grid", "recent apps", "volume up", "volume down",
            "take a screenshot", "quick settings", "open notifications", "swipe left", "swipe right", "swipe up", "swipe down", "go to sleep"};
    private static final String[] OVER_MUSIC = {"pause", "skip", "mute"};
    private static final double SURE = 0.86, OVER = 0.75, ONE_WORD = 0.80, AHEAD = 0.06;
    private static final java.util.Map<String, String[]> SOUNDS = new java.util.HashMap<>();
    static { for (String[] l : new String[][] {BY_EAR, OVER_MUSIC}) for (String c : l) SOUNDS.put(c, new String[] {Names.sound(c), hissless(c)}); }

    /** The sounds of these words, each without a hissing one at its beginning. */
    private static String hissless(String x) {
        StringBuilder b = new StringBuilder();
        for (String w : x.split(" ")) { String s = Names.sound(w); b.append(s.length() > 2 ? s.replaceFirst("^[sSfC]", "") : s); }
        return b.toString();
    }

    /** music: something plays and the microphone of a call is in use. */
    private static String byEar(String t, boolean music) {
        int words = t.split(" ").length;
        if (words > 3 || t.length() < 3 || t.length() > 24 || !music && words < 2) return null;
        String a = Names.sound(t), n = hissless(t), best = null;
        if (a.isEmpty()) return null;
        double top = 0, second = 0;
        for (int l = 0; l < (music ? 2 : 1); l++) for (String c : l == 0 ? BY_EAR : OVER_MUSIC) {
            String[] is = SOUNDS.get(c);
            double v = Names.alike(a, is[0]);
            if (music) v = Math.max(v, Math.max(Names.alike(a, is[1]), Names.alike(n, is[1])) - 0.02);
            if (v > top) { second = top; top = v; best = c; } else if (v > second) second = v;
        }
        if (best == null || top - second < AHEAD) return null;
        boolean one = best.indexOf(' ') < 0;
        if (one != words < 2 || top < (one ? ONE_WORD : music ? OVER : SURE)) return null;
        return best;
    }

    private Nearly() {}

    /** The command that was meant, or null. t is the sentence in small letters without polite words. music: said while something plays, with the microphone of a call. */
    static String command(String t, boolean music) {
        if (music && t.matches("(?:how|ow|oh|so) (?:numbers?|members)")) return "show numbers";
        String c = command(t);
        if (c != null) return c;
        for (String k : BY_EAR) if (k.equals(t)) return null;
        for (String k : OVER_MUSIC) if (k.equals(t)) return null;
        return byEar(t, music);
    }

    /** "Stop" that has lost its first sound. Only asked while a message or a call waits, where stopping is always the safe side. [feature: media filter] */
    static boolean stop(String t) { return t.matches("(?:top|tops|stock|stuff|step|steep|shop|chop|tough|stopped)(?: it| that)?"); }

    private static String command(String t) {
        int words = t.split(" ").length;
        if (words < 2 || words > 4) return null;
        for (String[] h : HEARD) if (t.matches(h[0])) return h[1].equals(t) ? null : h[1];
        if (words > 3) return null;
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
