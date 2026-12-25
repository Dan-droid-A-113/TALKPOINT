package com.talkpoint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [feature: learned words] Learns from being corrected. The recognizer writes the same wrong words again and again for the
 * same person: "open you see books" for "open YouTube". When a sentence wasn't understood, and is said again within a few
 * seconds and understood then, the two are laid side by side. If they differ in one place only, and it sounds alike there,
 * that place is remembered: "you see books" means "youtube".
 *
 * It's only looked at when nothing else fits, so whatever is understood without it keeps its meaning. After one correction
 * it asks first. After a yes, or the same correction again, it's done straight away. "No", "undo" or "go back" right after
 * takes it back. Names of people, numbers and everything that's written, searched or sent stay out of it, and what calls,
 * sends, deletes or turns something off is never reached this way without a question.
 *
 * Plain Java with no Android in it, so it can be tested on a computer.
 */
final class WordLearner {

    /** Where it's kept: heard and meant as the key, everything else about it as the value. */
    interface Shelf {
        Map<String, String> all();
        void put(String key, String value);
        void remove(String key);
    }

    /** How far a sentence reaches. Only what's harmless is done without asking. */
    enum Reach { FREE, ASK, NEVER }

    static final int MOST = 150;
    /** So long after a sentence that wasn't understood, the next one can be its correction. */
    static final long AGAIN_MS = 15_000;
    /** So long after something learned was used, "no" means that, and "go back" or "undo" for a shorter time. */
    static final long NO_MS = 10_000, BACK_MS = 6_000;

    /** From here on two stretches sound alike enough to ask about after one correction, when the rest of the sentence is the same. */
    private static final double ALIKE = 0.42;
    /** From here on it could be. It takes the same correction twice before it's asked about. */
    private static final double MAYBE = 0.25;
    /** The same for two whole sentences that have nothing in common to hold on to. */
    private static final double ALIKE_WHOLE = 0.70, MAYBE_WHOLE = 0.56;

    // ------------------------------------------------------------------ one thing learned

    static final class Word {
        final String heard, meant;          // small letters. A stretch of a sentence, or all of it
        final boolean whole;
        String before, after;               // the words next to it where it was learned, "" at either end. "*": anywhere
        int trust;                          // below 1: not used yet, or turned down. 1: asks first. From 2 on: no question
        int used;                           // how often it helped
        long day;                           // the last time it was corrected or used, in days since 1970

        Word(String heard, String meant, boolean whole, String before, String after) { this.heard = heard; this.meant = meant; this.whole = whole; this.before = before; this.after = after; }

        String key() { return heard + " = " + meant; }

        private String value() { return (whole ? "whole" : "part") + "\t" + before + "\t" + after + "\t" + trust + "\t" + used + "\t" + day; }

        /** Null when it's damaged. */
        static Word read(String key, String value) {
            int at = key.indexOf(" = ");
            String[] v = value == null ? new String[0] : value.split("\t", -1);
            if (at < 1 || at + 3 >= key.length() || v.length != 6) return null;
            Word w = new Word(key.substring(0, at), key.substring(at + 3), v[0].equals("whole"), v[1], v[2]);
            try { w.trust = Integer.parseInt(v[3]); w.used = Integer.parseInt(v[4]); w.day = Long.parseLong(v[5]); } catch (NumberFormatException e) { return null; }
            return w;
        }

        private boolean anywhere() { return before.equals("*"); }

        /** The sentence with what was meant in it, or null when what was heard isn't there. */
        private String in(Said x) {
            int n = count(heard), all = x.w.length;
            for (int len = n; len <= n + 1; len++) for (int i = 0; i + len <= all; i++) {
                if (whole != (len == all) || !x.is(i, len, heard)) continue;             // a stretch needs something else said with it
                if (!whole && !anywhere() && !(before.equals(i == 0 ? "" : x.w[i - 1]) && after.equals(i + len == all ? "" : x.w[i + len]))) continue;
                return (join(x.w, 0, i) + " " + meant + " " + join(x.w, i + len, all)).trim();
            }
            return null;
        }
    }

    /** A sentence with how every stretch of it sounds, worked out once and only where it's needed. */
    private static final class Said {
        final String[] w;
        private final String[][] words, sounds;
        Said(String t) { w = t.split(" "); words = new String[w.length][]; sounds = new String[w.length][]; }

        /** The same words there, or others that sound exactly the same: "skull done" for "scull done". Short ones only when they're the same. */
        boolean is(int i, int len, String heard) {
            if (words[i] == null) { words[i] = new String[w.length - i + 1]; sounds[i] = new String[w.length - i + 1]; }
            if (words[i][len] == null) words[i][len] = join(w, i, i + len);
            if (words[i][len].equals(heard)) return true;
            String s = soundOf(heard);
            if (s.length() < 5) return false;
            if (sounds[i][len] == null) sounds[i][len] = Names.sound(words[i][len]);
            return sounds[i][len].equals(s);
        }
    }

    private static final Map<String, String> SOUNDS = new HashMap<>();
    /** What was learned is looked through again and again, so how it sounds is kept. */
    private static synchronized String soundOf(String heard) {
        String s = SOUNDS.get(heard);
        if (s == null) { if (SOUNDS.size() > 4 * MOST) SOUNDS.clear(); SOUNDS.put(heard, s = Names.sound(heard)); }
        return s;
    }

    /** What a sentence was probably meant to be. */
    static final class Guess {
        final String said, sentence;
        final Word word;
        final boolean ask, harmless;
        Guess(String said, String sentence, Word word, boolean ask, boolean harmless) { this.said = said; this.sentence = sentence; this.word = word; this.ask = ask; this.harmless = harmless; }
    }

    // ------------------------------------------------------------------

    private final OneShot.World world;
    private final Shelf shelf;
    /** Sentences that weren't understood a moment ago, newest first, and when. */
    private final List<Object[]> open = new ArrayList<>();
    private Map<String, String> read;       // the shelf as it was last looked at, and what stood on it
    private List<Word> words = new ArrayList<>();
    private Guess last;                     // the last one that was carried out
    private long lastAt;

    WordLearner(OneShot.World w, Shelf s) { world = w; shelf = s; }

    private List<Word> words() {
        Map<String, String> now = shelf.all();
        if (!now.equals(read)) { words = read(now); read = now; }
        return words;
    }

    /** Everything on the shelf that's in order. */
    static List<Word> read(Map<String, String> all) {
        List<Word> out = new ArrayList<>();
        for (Map.Entry<String, String> e : all.entrySet()) { Word w = Word.read(e.getKey(), e.getValue()); if (w != null) out.add(w); }
        return out;
    }

    // ------------------------------------------------------------------ learning

    /** Whether the next sentence can teach anything, or take something back. */
    boolean waiting() { return last != null || !open.isEmpty(); }

    /** This wasn't understood. The next sentence may say what it should have been. */
    void missed(String said, long now) {
        String t = bare(said);
        solved(said);
        if (t.isEmpty() || t.split(" ").length > 10 || t.matches(".*\\d{4}.*|.*\\d( \\d){3}.*")) return;       // a lecture, or a phone number
        open.add(0, new Object[] {t, now});
        while (open.size() > 4) open.remove(open.size() - 1);
    }

    /** It was understood after all, by the AI or the text reader. */
    void solved(String said) { String t = bare(said); open.removeIf(o -> o[0].equals(t)); }

    /**
     * This was understood and carried out. If it corrects one of the sentences just before it, that's remembered; the word
     * is given back then, otherwise null. Whatever came before is settled now: a command in between means they had moved on.
     */
    Word done(String said, long now) {
        Word found = null;
        last = null;                                                    // from here on "go back" means this one
        for (Object[] o : open) {
            if (now - (Long) o[1] > AGAIN_MS) continue;
            double[] alike = new double[1];
            Word w = compare((String) o[0], bare(said), world, alike);
            if (w == null || reach(said, w) == Reach.NEVER) continue;
            found = correct(w, alike[0] >= (w.whole ? ALIKE_WHOLE : ALIKE), now);
            break;
        }
        open.clear();
        return found;
    }

    /**
     * What the second sentence puts right in the first one, or null when it's simply something else. Both as bare() makes them.
     * how[0] says how much alike the two are in that place.
     */
    static Word compare(String missed, String done, OneShot.World w, double[] how) {
        if (missed.equals(done) || missed.isEmpty() || done.isEmpty()) return null;
        String[] x = missed.split(" "), y = done.split(" ");
        if (x.length > 10 || y.length > 10) return null;
        int p = 0, s = 0;
        while (p < x.length && p < y.length && x[p].equals(y[p])) p++;
        while (s < x.length - p && s < y.length - p && x[x.length - 1 - s].equals(y[y.length - 1 - s])) s++;
        String a = join(x, p, x.length - s), b = join(y, p, y.length - s);
        if (a.isEmpty()) return null;                                                   // cut off, not heard wrongly: "scroll", then "scroll down"
        // A question to somebody in the room, unless the command is the same question.
        if (p == 0 && QUESTION.contains(x[0])) return null;
        boolean whole = p + s == 0 || b.isEmpty() || only(TINY, p > 0 ? x[0] : x[x.length - 1]) && p + s == 1;
        if (whole) { a = missed; b = done; }
        // Numbers and people are looked after elsewhere, and what's an app's real name was heard rightly.
        if (a.matches(".*\\d.*") || b.matches(".*\\d.*") || p > 0 && OneShot.appWord(a) || w.person(a) >= 0.93 || w.person(b) >= 0.9) return null;
        if (only(TINY, a) && (whole || count(a) > 1) || only(TINY, b)) return null;
        if (missed.matches("(?:.* )?[b-hj-z](?: .*)?")) return null;                    // "x", "c": a formula on the board
        double v = how[0] = alike(a, b);
        int m = count(a), n = count(b), more = Math.abs(syllables(a) - syllables(b));
        if (whole) {
            if (v < MAYBE_WHOLE || m > 5 || n > 5 || Math.abs(m - n) > 2 || more > 2) return null;
            if (m == 1 && (a.length() < 5 || COMMON.contains(a))) return null;             // said all day, to anyone
            return new Word(a, b, true, "", "");
        }
        if (m > 4 || n > 4 || v < MAYBE || more > (v >= ALIKE ? 2 : 1)) return null;
        // Everyday words mean this only in the very same place: "said a timer" is "set a timer", but nothing else that's said is.
        boolean everyday = only(COMMON, a) && m < 3 || a.replace(" ", "").length() < 5 || OneShot.appWord(a);
        return new Word(a, b, false, everyday ? p == 0 ? "" : x[p - 1] : "*", everyday ? s == 0 ? "" : x[x.length - s] : "*");
    }

    /** One more correction of this kind. */
    private Word correct(Word w, boolean alike, long now) {
        Word old = Word.read(w.key(), shelf.all().get(w.key()));
        if (old != null) {
            // The same in another place: then it isn't about the place.
            if (!old.whole && !old.anywhere() && !(old.before.equals(w.before) && old.after.equals(w.after))) old.before = old.after = "*";
            old.trust++;
            w = old;
        } else w.trust = alike ? 1 : 0;
        w.day = today();
        shelf.put(w.key(), w.value());
        tidy();
        return w;
    }

    /** What hasn't been needed for the longest time goes first, and before that what never proved right. */
    private void tidy() {
        List<Word> all = new ArrayList<>(words());
        if (all.size() <= MOST) return;
        all.sort((a, b) -> (a.trust < 1) != (b.trust < 1) ? a.trust < 1 ? -1 : 1 : a.day != b.day ? Long.compare(a.day, b.day) : Integer.compare(a.used, b.used));
        for (int i = 0; i < all.size() - MOST; i++) shelf.remove(all.get(i).key());
    }

    // ------------------------------------------------------------------ using it

    /** What was probably meant by a sentence that nothing fits, or null. fits: a rule understands it, and it can be done right now. */
    Guess guess(String said, Predicate<String> fits) {
        Said x = new Said(bare(said));
        if (x.w[0].isEmpty() || x.w.length > 10) return null;
        Guess best = null;
        for (Word w : words()) {
            if (w.trust < 1) continue;
            if (best != null && (count(best.word.heard) > count(w.heard) || count(best.word.heard) == count(w.heard) && best.word.trust >= w.trust)) continue;
            String y = w.in(x);
            if (y == null) continue;
            Reach r = reach(y, w);
            if (r == Reach.NEVER || !fits.test(y)) continue;
            best = new Guess(said, y, w, w.trust < 2 || r == Reach.ASK, r == Reach.FREE);
        }
        return best;
    }

    /** The person said yes to it. */
    void yes(Guess g) { change(g, w -> w.trust = Math.max(2, w.trust + 1)); }

    /** The person said no. It takes the same correction twice more before it's asked about again. */
    void no(Guess g) { change(g, w -> w.trust = -1); }

    /** It's being carried out now. */
    void used(Guess g, long now) { change(g, w -> w.used++); last = g; lastAt = now; open.clear(); }

    private void change(Guess g, java.util.function.Consumer<Word> how) {
        Word w = Word.read(g.word.key(), shelf.all().get(g.word.key()));
        if (w == null) return;                                          // taken off the list meanwhile
        how.accept(w);
        w.day = today();
        shelf.put(w.key(), w.value());
    }

    /** Instead of "yes", people often say the whole thing again. The same wrong words count as that too, as long as it's harmless. */
    static boolean again(String said, Guess g) {
        String t = bare(said);
        return t.equals(bare(g.sentence)) || g.harmless && t.equals(bare(g.said));
    }

    private static final Pattern NO = Pattern.compile("(?:no|nope|nah|wrong|nahi|galat|not that|not that one|not this|that's wrong|that is wrong|that was wrong|it's wrong|(?:that's |that is |that was )?not what i (?:said|meant|asked|wanted)(?: for)?|i didn't say that)(?: no| nope| that| wrong)*");
    private static final Pattern BACK = Pattern.compile("(?:no )?(?:undo|go back|back|cancel|never mind|stop)(?: that| it)?");

    static boolean isNo(String said) { String t = bare(said); return NO.matcher(t).matches() || BACK.matcher(t).matches(); }

    /**
     * What's said right after something learned was used. "No" takes it back, and that's all there is to do: true. "Undo" and
     * "go back" take it back as well, but still have to be carried out: false, like everything that has nothing to do with it.
     */
    boolean tookBack(String said, long now) {
        Guess g = last;
        if (g == null) return false;
        String t = bare(said);
        boolean no = NO.matcher(t).matches();
        // Going back says nothing against it when they had just said yes to it, or when "go back" was what they meant.
        if (now - lastAt > (no ? NO_MS : BACK_MS) || !no && (g.ask || !BACK.matcher(t).matches() || BACK.matcher(g.sentence).matches())) return false;
        last = null;
        // Something that has been right many times isn't wrong because they go back soon. It asks once more, that's all.
        if (!no && t.endsWith("back") && g.word.used >= 3) change(g, w -> w.trust = 1);
        else no(g);
        if (no) missed(g.said, now);                                    // and now they'll say what they did mean
        return no;
    }

    // ------------------------------------------------------------------ what may be reached this way

    private static final Pattern SHUT = Pattern.compile("kill yourself|(?:turn|switch|shut) (?:yourself|talkpoint) (?:off|down)|(?:turn|switch) off (?:yourself|talkpoint)|(?:shut ?down|stop|exit|quit|close|disable) talkpoint|talkpoint off");
    private static final Pattern FREE_TEXT = Pattern.compile("(?:type|write|dictate|enter text|spell|start typing|typing mode|ultra|talkpoint)\\b.*");
    /** Short commands about calls, sending, deleting, locking, and those after which Talkpoint hears nothing any more. */
    private static final Pattern SHORT = Pattern.compile("answer.*|pick up|hang up|(?:end|cut|reject)(?: the)? call|decline|speaker.*|turn on(?: the)? speaker|(?:un)?mute me|send.*|enter|press enter|lock.*|power menu|sleep|go to sleep|stop listening"
            + "|(?:pause|turn off)(?: the)? (?:microphone|mic|talkpoint)|microphone off|clear.*|backspace|cut|paste|undo.*|redo.*");
    private static final Pattern TAP = Pattern.compile("(?:press and hold|long press|double tap|tap|click|press|select|touch|hit|choose)(?: on)?(?: the)? (.+?)(?: button| icon)?");
    private static final Pattern OPEN = Pattern.compile("(?:open|launch|start|go to) (?:the app |app )?(.+)");
    /** Whatever else it is: with one of these words in it, it's asked about. */
    private static final Pattern DANGER = Pattern.compile(".*\\b(?:call|dial|send|text|message|reply|post|share|submit|pay|payment|payments|buy|order|purchase|book|transfer|recharge|bank|wallet|upi|paytm|phone ?pe|g ?pay|bhim|delete|remove|erase|clear|reset|uninstall|log ?out|sign ?out|block|report|turn off talkpoint)\\b.*");

    /** Which kinds of requests are harmless, and which are asked about. By name, so that a part of Talkpoint can be taken out without this noticing. */
    private static final Set<String> HARMLESS = set("MEDIA SEEK VOLUME BRIGHTNESS RINGER INFO SWITCH PHOTO CONTROLS HISTORY LIST LIST_READ NOTES READ RECORDINGS CLOSE_APP ASSISTANT"),
            ASKED = set("CLOSE_APPS CLEAR_NOTIFICATIONS PANIC CLASS FEATURE UNDO AGAIN RECORD RECORD_STOP REPLAY");

    /** What this sentence would do, as far as that matters here. NEVER is also what isn't a command at all. */
    static Reach reach(String sentence, OneShot.World w) {
        String t = bare(sentence);
        if (t.isEmpty() || SHUT.matcher(t).matches() || FREE_TEXT.matcher(t).matches()) return Reach.NEVER;
        Reach r;
        Matcher m;
        OneShot o = OneShot.parse(sentence, w);
        if (o != null) {
            if (!o.who.isEmpty() && o.kind != OneShot.Kind.VOLUME) return Reach.NEVER;       // people
            String k = o.kind.name();
            if (k.equals("STEPS")) return w.shortcut(Fuzzy.normalize(sentence)) != null ? Reach.ASK : Reach.NEVER;       // "good night": a shortcut can do anything
            if (ASKED.contains(k) || k.equals("NOTES") && !o.app.isEmpty()) return Reach.ASK;
            if (k.equals("LOOK")) return o.text.isEmpty() ? Reach.FREE : Reach.NEVER;          // [feature: look at the screen] with a command behind it, it could be anything
            if (!HARMLESS.contains(k)) return Reach.NEVER;               // whatever has somebody's own words in it: messages, notes, searches, places
            r = k.equals("SWITCH") && !o.on ? Reach.ASK : Reach.FREE;       // turning something off
        } else if (OneShot.everyday(sentence)) r = Reach.FREE;           // the torch, timers and alarms
        else if (SHORT.matcher(t).matches()) return w.command(sentence) ? Reach.ASK : Reach.NEVER;
        else if ((m = TAP.matcher(t)).matches()) {
            Guard.Say g = Guard.press(m.group(1), "");
            r = g == Guard.Say.GO ? Reach.FREE : g == Guard.Say.ASK ? Reach.ASK : Reach.NEVER;
        } else if (OPEN.matcher(t).matches() || w.command(sentence)) r = Reach.FREE;
        else return Reach.NEVER;
        return r == Reach.FREE && DANGER.matcher(t).matches() ? Reach.ASK : r;
    }

    /** The same for a sentence with something learned in it. In a search the app's name counts as well: "open you see books and search for cricket". What's looked for never does. */
    private Reach reach(String sentence, Word w) {
        Reach r = reach(sentence, world);
        OneShot o = r != Reach.NEVER || w.whole ? null : OneShot.parse(sentence, world);
        return o != null && (o.kind == OneShot.Kind.SEARCH || o.kind == OneShot.Kind.PLAY) && bare(o.app).equals(w.meant) && !(" " + bare(o.text) + " ").contains(" " + w.meant + " ") ? Reach.FREE : r;
    }

    // ------------------------------------------------------------------ words

    private static final Pattern POLITE = Pattern.compile("^(?:(?:hey |ok |okay )?talkpoint )?(?:(?:please|can you|could you|will you|would you|i want to|i want you to|just|now|ok|okay|hey|and|so|um+|uh+|hmm+|erm) )*");
    private static final Map<String, String> DIGITS = new HashMap<>();
    static {
        String[] n = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty").split(" ");
        for (int i = 0; i < n.length; i++) DIGITS.put(n[i], String.valueOf(i));
        String[] t = "thirty forty fifty sixty seventy eighty ninety".split(" ");
        for (int i = 0; i < t.length; i++) DIGITS.put(t[i], String.valueOf(30 + 10 * i));
        DIGITS.put("hundred", "100");
    }

    /** The sentence as it's compared: small letters, no polite words, numbers as digits, and one word for verbs that mean the same. */
    static String bare(String said) {
        String t = POLITE.matcher(Fuzzy.normalize(said)).replaceFirst("").replaceAll("(?: please| for me)+$", "").replaceAll("\\b([ap]) m\\b", "$1m").replaceAll("\\bper cent\\b", "percent").trim();
        t = t.replaceFirst("^launch (?=.)", "open ").replaceFirst("^(?:tap on|(?:click|press)(?: on)?)(?: the)? (?!enter$|and hold |here$|it$)(?=.)", "tap ");
        StringBuilder b = new StringBuilder();
        for (String w : t.split(" ")) b.append(b.length() == 0 ? "" : " ").append(DIGITS.getOrDefault(w, w));
        return b.toString();
    }

    private static final Set<String> QUESTION = set("what what's why how when where who which is are was were do does did can could shall should would will have has am isn't aren't don't doesn't didn't");

    /** Words with hardly any meaning of their own. A sentence of nothing else was never meant for Talkpoint. */
    private static final Set<String> TINY = set("the a an and of to in on at it is this that so or if as be are was were we i you he she they them him her his my your our its it's that's there here with by from for but not no yes can will would do does did have has had am been being "
            + "then than when what which who how where why very just also too let us me all any some each other one same about into over because now ok okay right well say said see get got like know think mean means sir");

    /** Said all day long, to anybody. On its own none of these is ever taken for a command, and next to other words only where it was learned. */
    private static final Set<String> COMMON = set("time times way day today tomorrow night morning evening class people person man boy girl friend friends food water tea coffee lunch dinner house home room door window table chair road car bus train school college work job exam test paper book books pen phone number numbers "
            + "point points line lines page part parts side end start first second last next thing things something anything nothing everything someone anyone everyone nobody question answer problem example case value values system power force area level total equation function figure figures slide slides lecture topic chapter unit data "
            + "good bad big small new old high low long short full same different simple easy hard hot cold fast slow great nice fine sure true false correct wrong possible important particular general whole half double single many much more most less least few little lot enough only even still already again always never sometimes maybe perhaps really actually basically exactly simply "
            + "go going goes gone went come coming comes came take taking takes taken took give given gives gave make making makes made put use used using find found look looking looks show shown shows tell told talk talking ask asked call called try tried want wanted need needed keep kept leave left let lets stay sit stand run walk eat drink sleep read write wrote written play hear heard listen speak spoke spoken learn teach study understand understood remember forget wait stop open close move turn change bring buy sell pay send meet help happen happened feel "
            + "up down out off back away around under between before after during while until since through without within against again please thanks thank hello hi hey bye sorry welcome yeah yep hmm oh ah both either every another such those these their therefore however whether must may might shall should could cannot can't won't don't didn't doesn't isn't "
            + "once twice three four five six seven eight nine ten hundred two");

    static { COMMON.addAll(TINY); }

    private static Set<String> set(String s) { return new HashSet<>(Arrays.asList(s.split(" "))); }

    private static boolean only(Set<String> which, String words) { for (String w : words.split(" ")) if (!which.contains(w)) return false; return true; }

    private static int count(String s) { return s.isEmpty() ? 0 : s.split(" ").length; }

    private static String join(String[] w, int from, int to) { return from >= to ? "" : String.join(" ", Arrays.copyOfRange(w, from, to)); }

    /** 0 to 1: how much two stretches sound alike, or else look alike. The recognizer likes to put a "the" where there was none. */
    static double alike(String a, String b) {
        String x = a.replaceFirst("^(?:the|a|an) (?=.)", ""), y = b.replaceFirst("^(?:the|a|an) (?=.)", "");
        return Math.max(Names.alike(Names.sound(x), Names.sound(y)), Fuzzy.ratio(x.replace(" ", ""), y.replace(" ", "")) - 0.15);
    }

    private static int syllables(String s) {
        int n = 0;
        boolean was = false;
        for (char c : Names.sound(s).toCharArray()) { boolean v = "aeiou".indexOf(c) >= 0; if (v && !was) n++; was = v; }
        return Math.max(1, n);
    }

    private static long today() { return System.currentTimeMillis() / 86_400_000L; }
}
