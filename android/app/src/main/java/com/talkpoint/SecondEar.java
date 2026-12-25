package com.talkpoint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * [feature: second listener] Listening to the same words once more, when the phone's recognizer didn't make them clear.
 *
 * The phone's recognizer is the better listener, but it doesn't know what can be meant: it writes "debtly" for "tap three" and
 * "you see books" for "YouTube". A second, much smaller one (Whistle by Cactus Compute, 17 MB) can be told which words to
 * expect right now: the numbers on the screen, the likely names, the installed apps. What it hears is never taken as it is.
 * It only makes the first answer clearer: both the same, go on; only the second one, ask.
 *
 * This class is the thinking behind it, without anything of Android, so it can be tested on a computer: the words it's told to
 * expect, the sound as a file, what its answer says, and what may be made of it. Whistle runs it.
 */
final class SecondEar {

    private SecondEar() {}

    static final int RATE = 16000;

    // ------------------------------------------------------------------ the words that can be meant right now

    /** Said all day, and all of them can be taken back or do no harm. Only these are ever done without a question. */
    private static final List<String> HARMLESS = Arrays.asList("go back", "go home", "scroll down", "scroll up", "scroll left", "scroll right", "recent apps",
            "show numbers", "hide numbers", "number mode", "show grid", "hide grid", "open notifications", "quick settings", "volume up", "volume down",
            "turn on the torch", "turn off the torch", "take a screenshot");
    /** Said often as well, but these reach other people, or can't be taken back so easily. They're asked about. */
    private static final List<String> OTHERS = Arrays.asList("ultra mode", "lock the phone", "go to sleep", "delete last word", "send it", "answer the call", "hang up", "take a photo", "read this", "clear notifications", "record action");

    static List<String> commands() { List<String> all = new ArrayList<>(HARMLESS); all.addAll(OTHERS); return all; }

    /** Listened for the way people say it, and passed on the way Talkpoint's rules know it. */
    static String asRule(String s) { return s.equals("take a screenshot") ? "take screenshot" : s.equals("lock the phone") ? "lock phone" : s; }

    /** The same request in the words used here: "press settings" is "tap settings". */
    private static String plain(String said) {
        return Fuzzy.normalize(said).replaceFirst("^(?:please |can you |could you )", "").replaceFirst("^(?:press|click|select|touch|hit|choose|tap)(?: on)?(?: the)? (?=.)", "tap ").replaceFirst("^launch (?=.)", "open ").replaceFirst("^(?:ring|dial|phone) (?=.)", "call ");
    }

    private static final String[] ONES = {"", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"};
    private static final String[] TENS = {"", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"};

    /** 23 as it's said. */
    static String inWords(int n) {
        if (n < 1 || n > 199) return String.valueOf(n);
        if (n >= 100) return "one hundred" + (n == 100 ? "" : " " + inWords(n - 100));
        return n < 20 ? ONES[n] : TENS[n / 10] + (n % 10 == 0 ? "" : " " + ONES[n % 10]);
    }

    /** Numbers up to most are on the screen. */
    static List<String> numbers(int most) {
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= most; i++) out.add(inWords(i));
        out.add("tap");
        for (int i = 1; i <= most; i++) out.add("tap " + inWords(i));
        return out;
    }

    /** Names of apps, and what's written on the screen: with the word that goes in front of them. */
    static List<String> named(String verb, Collection<String> names) {
        Set<String> out = new LinkedHashSet<>();
        for (String n : names) {
            String s = Fuzzy.normalize(n);
            // A sentence isn't a button, and a lone letter or number is no help.
            if (s.length() >= 3 && s.split(" ").length <= 4 && !s.matches("[\\d ]+")) out.add(verb + " " + s);
        }
        return new ArrayList<>(out);
    }

    /** Everyone's first name, or the first word of it that's long enough to be one, with what's said in front of a name. */
    static List<String> people(Collection<Names.Entry> all, String verb) {
        Set<String> out = new LinkedHashSet<>();
        for (Names.Entry e : all) for (int i = 0; i < e.words.length; i++) {
            if (e.words[i].length() < 3) continue;
            SOUNDS.put(e.words[i], e.sounds[i]);                 // worked out when the contacts were read
            out.add((verb + " " + e.words[i]).trim());
            break;
        }
        return new ArrayList<>(out);
    }

    /**
     * The max of these that sound most like what the recognizer wrote, however little that may be. "Opan Vahat said" is far from
     * "open WhatsApp", but everything else is further. It works both ways: a short list is heard better than a long one, and
     * what doesn't sound like it at all can't be heard by mistake.
     */
    static List<String> likely(String written, Collection<String> all, int max) {
        final String w = Names.sound(plain(written));
        List<Object[]> order = new ArrayList<>();
        for (String x : new LinkedHashSet<>(all)) order.add(new Object[] {x, Names.alike(w, soundOf(x))});
        Collections.sort(order, (a, b) -> Double.compare((Double) b[1], (Double) a[1]));
        List<String> out = new ArrayList<>();
        for (Object[] o : order) if (out.size() < max) out.add((String) o[0]);
        return out;
    }

    private static final Map<String, String> SOUNDS = new java.util.concurrent.ConcurrentHashMap<>();

    /** The same words come up again and again, and working out how they sound takes longer than comparing them. */
    private static String soundOf(String s) {
        if (SOUNDS.size() > 6000) SOUNDS.clear();
        StringBuilder b = new StringBuilder();
        for (String w : s.split(" ")) { String x = SOUNDS.get(w); if (x == null) SOUNDS.put(w, x = Names.sound(w)); b.append(x); }
        return b.toString().replaceAll("(.)\\1+", "$1");
    }

    /** The list as the program wants it: one per line. */
    static String file(Collection<String> words) { return String.join("\n", new LinkedHashSet<>(words)) + "\n"; }

    // ------------------------------------------------------------------ the sound

    private static final int FRAME = RATE / 100;             // 10 ms
    private static final int BEFORE = 30, AFTER = 35;       // frames that are kept around the words

    /**
     * Only the words, with a third of a second of the room around them. The sound that's kept begins well before the recognizer wrote
     * the first word, and with a second of nothing in front the second listener hears worse. Where no voice stands out, all of it.
     */
    static float[] trim(float[] sound) {
        int n = sound.length / FRAME;
        if (n < BEFORE + AFTER) return sound;
        double[] loud = new double[n];
        for (int f = 0; f < n; f++) { double e = 0; for (int i = f * FRAME; i < (f + 1) * FRAME; i++) e += sound[i] * sound[i]; loud[f] = Math.sqrt(e / FRAME); }
        double[] sorted = loud.clone();
        Arrays.sort(sorted);
        double room = sorted[n / 10], top = sorted[n - 1 - n / 50];
        double least = Math.max(room * 2.5, top * 0.06);
        if (least >= top) return sound;
        int first = -1, last = -1, run = 0;
        for (int f = 0; f < n; f++) {
            run = loud[f] > least ? run + 1 : 0;
            if (run >= 3) { if (first < 0) first = f - 2; last = f; }       // a click isn't a word
        }
        if (first < 0) return sound;
        int a = Math.max(0, first - BEFORE) * FRAME, b = Math.min(n, last + 1 + AFTER) * FRAME;
        return b - a >= sound.length ? sound : Arrays.copyOfRange(sound, a, b);
    }

    /** The sound as a file that every program can read: one channel, 16 bit. */
    static byte[] wav(float[] sound) {
        int n = sound.length * 2;
        byte[] b = new byte[44 + n];
        put(b, 0, "RIFF"); put(b, 4, 36 + n, 4); put(b, 8, "WAVEfmt "); put(b, 16, 16, 4); put(b, 20, 1, 2); put(b, 22, 1, 2);
        put(b, 24, RATE, 4); put(b, 28, RATE * 2, 4); put(b, 32, 2, 2); put(b, 34, 16, 2); put(b, 36, "data"); put(b, 40, n, 4);
        for (int i = 0; i < sound.length; i++) put(b, 44 + 2 * i, Math.round(Math.max(-1f, Math.min(1f, sound[i])) * 32767), 2);
        return b;
    }

    private static void put(byte[] b, int at, String s) { for (int i = 0; i < s.length(); i++) b[at + i] = (byte) s.charAt(i); }
    private static void put(byte[] b, int at, int v, int bytes) { for (int i = 0; i < bytes; i++) b[at + i] = (byte) (v >> 8 * i); }

    // ------------------------------------------------------------------ its answer

    /** What it heard, and how sure it was of each word (0 to 1, or -1 when it didn't say). */
    static final class Said {
        final String text;
        final List<String> words = new ArrayList<>();
        final List<Double> sure = new ArrayList<>();
        Said(String t) { text = t; }
        /** Of the word it was least sure of. */
        double least() { double v = 1; for (double d : sure) v = Math.min(v, d); return sure.isEmpty() ? -1 : v; }
        /** Of the last word: in "tap six" that's the one that counts. */
        double last() { return sure.isEmpty() ? -1 : sure.get(sure.size() - 1); }
        @Override public String toString() { return text; }
    }

    /**
     * Reads what the program wrote: {"text":"Tap six.","language":"en","words":[{"word":"Tap","start":0.40,"end":0.64,"probability":0.268},…],…}.
     * A later version of it may write only the words, so a plain line is taken as well. Null when there's no answer in it.
     */
    static Said read(String out) {
        if (out == null) return null;
        Map<String, Object> o = Json.firstObject(out);
        if (o != null && o.containsKey("text")) {
            Said s = new Said(Json.text(o, "text").trim());
            Object w = o.get("words");
            if (w instanceof List) for (Object x : (List<?>) w) {
                Object p = Json.at(x, "probability");
                s.words.add(Json.text(x, "word").trim());
                s.sure.add(p instanceof Number ? ((Number) p).doubleValue() : -1);
            }
            return s;
        }
        if (o != null) return null;                              // {"error": …}
        String last = "";
        for (String l : out.split("\n")) if (!l.trim().isEmpty()) last = l.trim();
        return last.isEmpty() || last.startsWith("{") || last.matches("(?i)\\S*(cactus|/)\\S*:.*|.*\\b(error|cannot|usage|not found|denied)\\b.*") ? null : new Said(last);        // "…/libcactus.so: said.wav holds no audio"
    }

    // ------------------------------------------------------------------ what may be made of both answers together

    static final class Meant {
        final int number;               // one on the screen, or 0
        final String sentence;          // or something to do, or ""
        final boolean sure;             // go on with it. Otherwise it's only worth a question
        Meant(int n, String s, boolean y) { number = n; sentence = s; sure = y; }
        @Override public String toString() { return (number > 0 ? String.valueOf(number) : sentence) + (sure ? "" : "?"); }
    }

    /** Short enough to be a number or a command that came out wrong. Freer sentences are for the AI, and it shouldn't have to wait. */
    static boolean brief(String said, int words) { String t = Fuzzy.normalize(said); return !t.isEmpty() && t.split(" ").length <= words; }

    /** How much these two sentences sound alike, 0 to 1. */
    static double alike(String a, String b) { return Names.alike(Names.sound(plain(a)), soundOf(b)); }

    /**
     * Whether listening twice can help at all. When Talkpoint listens without its name, everything people in the room say comes past
     * here too. Only what comes near something that can be meant is worth it: of 168 short pieces of lectures 5 did, of 129 commands
     * and names that came out wrong 118. addressed: it was surely said to Talkpoint. likely: what can be meant, the nearest first.
     */
    static boolean worth(String written, List<String> likely, int most, boolean addressed, boolean expected) {
        // A lone number can turn into anything: "right" was "one".
        if (most > 0 && (addressed || expected) && brief(written, 2)) return true;
        if (most > 0 && brief(written, 4) && alike(written, likely(written, numbers(most), 1).get(0)) >= 0.5) return true;
        return !likely.isEmpty() && brief(written, 6) && alike(written, likely.get(0)) >= (addressed ? 0.35 : 0.62);
    }

    /**
     * No rule fits what was written, or nothing here has that name. Which of the sentences that can be meant comes nearest to what both
     * listeners wrote? "Turn on the torque" and "turner on the door" are both nearest to "turn on the torch". Both can be wrong and
     * the answer still right, and what only one of them made up doesn't get far. Null when nothing is near enough.
     */
    static Meant command(String written, Said second, Collection<String> expected, boolean addressed) {
        if (second == null || second.text.isEmpty()) return null;
        String said = plain(written), again = plain(second.text), a = Names.sound(said), b = Names.sound(again), best = null;
        if (!addressed && brief(said, 1) && brief(again, 1)) return null;                   // "class" is close to "call Asha"
        boolean tap = tap(written) || tap(second.text);                                      // "the pile" isn't "tap all"
        double top = 0, next = 0;
        for (String x : expected) {
            if (!x.contains(" ") || Fuzzy.number(x) >= 0 || x.startsWith("tap ") && (!tap || Fuzzy.number(x.substring(4)) >= 0)) continue;       // numbers have their own way
            double v = (Names.alike(a, soundOf(x)) + Names.alike(b, soundOf(x))) / 2;
            if (v > top) { next = top; top = v; best = x; } else if (v > next) next = v;
        }
        if (best == null) return null;
        if (top >= DO && top - next >= AHEAD && (HARMLESS.contains(best) || best.startsWith("open "))) return new Meant(0, best, true);
        return addressed ? top >= ASK ? new Meant(0, best, false) : null : top >= ROOM && top - next >= CLEAR ? new Meant(0, best, false) : null;
    }

    /** Whether it began with "tap", or with what that's written as. */
    static boolean tap(String said) { return alike(plain(said).split(" ")[0], "tap") >= 0.7; }

    /** The word that was said in front of a name: "text" in "text bobble I'll be late". Heard together, both are heard better. */
    static String before(String name, String sentence) {
        String n = Fuzzy.normalize(name), s = " " + Fuzzy.normalize(sentence) + " ";
        int at = n.isEmpty() ? -1 : s.indexOf(" " + n + " ");
        if (at <= 0) return "";
        String front = s.substring(0, at).trim();
        return front.substring(front.lastIndexOf(' ') + 1);
    }

    /** Which of the names that could be meant it heard, "" for none. near is what it was told to expect, so the name is the last word. */
    static String nameIn(Said second, List<String> near) {
        String s = second == null ? "" : " " + Fuzzy.normalize(second.text).replaceAll("'s\\b", "") + " ";
        for (String x : near) { String n = x.substring(x.lastIndexOf(' ') + 1); if (s.contains(" " + n + " ")) return n; }
        return "";
    }

    /** From here on it's worth a question. */
    private static final double ASK = 0.60;
    /** From here on, and this far ahead of everything else, it's as good as understood. */
    private static final double DO = 0.75, AHEAD = 0.08;
    /** When it can have been anyone in the room, a wrong question is worse than none: the next "okay" would answer it. */
    private static final double ROOM = 0.85, CLEAR = 0.05;

    /**
     * Numbers up to most are on the screen, and what was written is no clear one. When both listeners come to the same number, it's
     * that one. A number that only the second one heard is worth a question, never a press. Null when it's no help.
     * expected: a number is what comes next, or it was surely said to Talkpoint.
     */
    static Meant number(List<String> written, Said second, int most, boolean expected) {
        if (second == null) return null;
        // Told to expect number words, it writes "two" and not "to". So what only sounds like one doesn't count here: "that nine" does, "tap it" doesn't.
        NumberSounds.Guess a = NumberSounds.of(written, most, expected), b = NumberSounds.of(Collections.singletonList(second.text), most, false);
        if (b == null || !b.sure && !(expected && Fuzzy.normalize(second.text).matches(".* (" + b.number + "|" + inWords(b.number) + ")"))) return null;
        return new Meant(b.number, "", a != null && a.number == b.number);
    }
}
