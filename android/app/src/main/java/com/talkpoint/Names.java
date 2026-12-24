package com.talkpoint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finds the person whose name sounds most like what the speech recognizer wrote.
 *
 * The recognizer knows English far better than it knows Indian names, so it writes the nearest
 * English it can: "Gokul" becomes "Google", "Katin" becomes "cutting". Comparing letters can't
 * undo that, so both sides are first turned into sounds, and then compared with a cost for each
 * change that follows how such mistakes are really made: vowels and "h" are cheap to change, "k"
 * and "g" are close, "k" and "m" are not.
 *
 * Plain Java with no Android in it, so it can be tested on a computer.
 */
final class Names {

    private Names() {}

    /** At least this, and clearly ahead of the next person: go on without asking. */
    static final double SURE = 0.80;
    /** Below this it isn't a match at all. In between, ask. */
    static final double MAYBE = 0.60;
    /** How far ahead of the next person a match has to be. */
    static final double LEAD = 0.12;

    // ------------------------------------------------------------------ spelling to sound

    /**
     * How a name or an English word sounds, one letter per sound. Lower case for most;
     * C = ch, S = sh, Z = zh. Vowels are a e i o u only, never doubled.
     */
    static String sound(String s) {
        StringBuilder out = new StringBuilder();
        for (String w : Fuzzy.normalize(s).split(" ")) out.append(word(w));
        return out.toString().replaceAll("(.)\\1+", "$1");
    }

    private static String word(String w) {
        String t = w.replaceAll("'s$", "").replaceAll("[^a-z]", "");
        if (t.isEmpty()) return "";
        // English endings the recognizer likes to use.
        t = t.replaceAll("([^aeiou])le$", "$1ul")          // Google → googul
                .replaceAll("([^aeiou])les$", "$1uls")
                .replaceAll("tion$", "San").replaceAll("ture$", "Car").replaceAll("sion$", "San")
                .replaceAll("([^aeiou])ing$", "$1in")       // cutting → cuttin
                .replaceAll("ight", "ait").replaceAll("igh", "ai")
                .replaceAll("^wr", "r").replaceAll("^kn", "n").replaceAll("^ps", "s")
                .replaceAll("ough", "o").replaceAll("augh", "o");
        if (t.length() > 3) t = t.replaceAll("([aeiou][^aeiouwxy])e$", "$1");       // late, home
        t = t.replaceAll("ce(?=$|[^h])", "se").replaceAll("ci", "si").replaceAll("cy", "si");
        t = t.replace("ksh", "ks").replace("x", "ks").replace("ck", "k").replace("sch", "S").replace("tch", "C").replace("ch", "C").replace("sh", "S")
                .replace("ph", "f").replace("th", "t").replace("dh", "d").replace("bh", "b").replace("kh", "k")
                .replace("gh", "g").replace("jh", "j").replace("wh", "v").replace("zh", "l")      // Tamil zh: Yazhini
                .replace("dg", "j").replace("qu", "kv").replace("q", "k");
        t = t.replace("ee", "i").replace("ea", "i").replace("ie", "i").replace("oo", "u").replace("ou", "u")
                .replace("au", "o").replace("aw", "o").replace("ai", "e").replace("ay", "e").replace("ey", "e").replace("ei", "e").replace("aa", "a");
        // u in a closed English syllable is the a of "Katin": cutting, sunny.
        t = t.replaceAll("^([^aeiou]*)u(?=([^aeiou])\\2)", "$1a");
        t = t.replaceAll("^y(?=[aeiou])", "y").replaceAll("(?<=[aeiou])y(?=[aeiou])", "y").replaceAll("(?<=[^aeiouy])y(?=[aeiou])", "y")
                .replaceAll("y(?![aeiou])", "i").replace("iy", "y");
        t = t.replace("w", "v").replace("c", "k").replace("z", "s");
        return t.replaceAll("(.)\\1+", "$1");
    }

    private static boolean vowel(char c) { return "aeiou".indexOf(c) >= 0; }

    /** What a sound is worth: leaving out a vowel or an h changes a name little. */
    private static double weight(char c) {
        if (vowel(c)) return 0.42;
        switch (c) {
            case 'h': return 0.25;
            case 'y': return 0.35;
            case 'v': return 0.75;
            case 'n': case 'm': case 'r': case 'l': return 0.8;
            default: return 1;
        }
    }

    private static final double[][] SWAP = new double[128][128];
    private static void near(String pairs, double cost) {
        for (String p : pairs.split(" ")) SWAP[p.charAt(0)][p.charAt(1)] = SWAP[p.charAt(1)][p.charAt(0)] = cost;
    }
    static {
        for (char a = 0; a < 128; a++) for (char b = 0; b < 128; b++)
            SWAP[a][b] = a == b ? 0 : vowel(a) && vowel(b) ? 0.3 : vowel(a) || vowel(b) ? 1.1 : 0.95;
        near("ae ei ou ao", 0.15);
        near("ai au eo iu eu io", 0.26);
        near("sS", 0.15);
        near("kg td pb Cj fv vb", 0.30);
        near("SC sC Sj sj", 0.40);
        near("nm lr rd ln", 0.50);
        near("pf bf dj tC ts dS tS dl vm bm", 0.60);
        near("vu vo yi ye hk hg gy jy", 0.40);
    }

    private static double swap(char a, char b) { return SWAP[a & 127][b & 127]; }

    /** 1 for the same sounds, falling with every change needed to turn one into the other. */
    static double alike(String a, String b) {
        int n = a.length(), m = b.length();
        if (n == 0 || m == 0) return 0;
        double[] prev = new double[m + 1], cur = new double[m + 1];
        for (int j = 1; j <= m; j++) prev[j] = prev[j - 1] + drop(b, j - 1);
        for (int i = 1; i <= n; i++) {
            cur[0] = prev[0] + drop(a, i - 1);
            for (int j = 1; j <= m; j++) {
                double v = prev[j - 1] + swap(a.charAt(i - 1), b.charAt(j - 1));
                v = Math.min(v, prev[j] + drop(a, i - 1));
                v = Math.min(v, cur[j - 1] + drop(b, j - 1));
                cur[j] = v;
            }
            double[] t = prev; prev = cur; cur = t;
        }
        double size = Math.max(size(a), size(b));
        // Names start clearly more often than they end clearly, so a different first sound counts extra.
        double start = a.charAt(0) == b.charAt(0) ? 0 : 0.35 * Math.min(1, swap(a.charAt(0), b.charAt(0)));
        return Math.max(0, 1 - (prev[m] + start) / size);
    }

    private static double drop(String s, int i) {
        char c = s.charAt(i);
        double w = weight(c);
        // "cover" is said "kava": an r after a vowel is hardly there, and last sounds get swallowed.
        if (c == 'r' && i > 0 && vowel(s.charAt(i - 1)) && (i == s.length() - 1 || !vowel(s.charAt(i + 1)))) w = 0.4;
        else if (i == s.length() - 1) w *= 0.8;
        return w;
    }

    private static double size(String s) {
        double v = 0;
        for (int i = 0; i < s.length(); i++) v += weight(s.charAt(i));
        return Math.max(v, 1.6);
    }

    // ------------------------------------------------------------------ people

    /** A contact, ready to be compared. */
    static final class Entry {
        final String plain;                 // lower case Latin letters
        final String[] words;
        final String[] sounds;              // of each word
        final String whole;
        double lift;                        // a little more for people you often name, 0 to about 0.04
        Entry(String plain) {
            this.plain = plain;
            words = plain.split(" ");
            sounds = new String[words.length];
            for (int i = 0; i < words.length; i++) sounds[i] = sound(words[i]);
            whole = sound(plain);
        }
    }

    static final class Hit {
        final int index;                    // into the list of people
        final double score;                 // 0 to 1; 0.95 and up is the name as it is written
        final String part;                  // the sounds of the part of the name that fitted
        Hit(int index, double score, String part) { this.index = index; this.score = score; this.part = part; }
        @Override public String toString() { return index + ":" + String.format(Locale.ROOT, "%.2f", score); }
    }

    /** How well what was said names this person. 1 for the full name as saved, about 0.95 for the first name. */
    static double score(String said, String key, Entry p) { return score(said, key, p, new String[1]); }

    private static double score(String said, String key, Entry p, String[] part) {
        part[0] = p.whole;
        if (said.isEmpty()) return 0;
        if (said.equals(p.plain)) return 1;
        String joined = said.replace(" ", "");
        if (joined.length() >= 3 && joined.equals(p.plain.replace(" ", ""))) return 0.99;
        double best = 0;
        int n = said.split(" ").length;
        for (int i = 0; i < p.words.length; i++) {
            StringBuilder written = new StringBuilder(), heard = new StringBuilder();
            for (int k = i; k < p.words.length && k < i + Math.max(2, n); k++) {
                written.append(p.words[k]);
                heard.append(p.sounds[k]);
                double later = i == 0 ? 0 : 0.03;           // first names win over last names
                if (written.length() < 2) continue;         // an initial on its own is not a name
                double v = joined.equals(written.toString()) ? 0.95 - later : key.length() < 3 ? 0 : key.contentEquals(heard) ? 0.93 - later
                        : heard.length() >= 3 ? 0.92 * alike(key, heard.toString()) - later : 0;
                if (v > best) { best = v; part[0] = heard.toString(); }
            }
        }
        double v = key.length() < 3 ? 0 : key.equals(p.whole) ? 0.97 : 0.92 * alike(key, p.whole);
        if (v > best) { best = v; part[0] = p.whole; }
        v = cutShort(key, p.sounds[0]);
        if (v > best) { best = v; part[0] = p.sounds[0]; }
        return best;
    }

    /** Only the start of the name was caught: "Sushi" for Sushindar. Enough to ask, never enough to be sure. */
    private static double cutShort(String key, String name) {
        if (key.length() < 4 || name.length() < key.length() + 2) return 0;
        double v = Math.max(alike(key, name.substring(0, key.length())), alike(key, name.substring(0, key.length() - 1)));
        return v < 0.85 ? 0 : 0.74 * v;
    }

    /**
     * Everyone who might have been meant, best first, down to MAYBE. several holds every way the
     * recognizer wrote it; the first one is its favourite and counts slightly more.
     */
    static List<Hit> find(List<String> several, List<Entry> people, int max) {
        double[] best = new double[people.size()];
        String[] parts = new String[people.size()], part = new String[1];
        int nth = 0;
        for (String one : several) {
            String s = tidy(one), key = sound(s);
            if (s.isEmpty()) continue;
            String spelt = spelled(s);
            if (spelt != null) { s = spelt; key = sound(s); }
            double less = Math.min(0.06, 0.02 * nth++);
            for (int i = 0; i < best.length; i++) {
                double v = score(s, key, people.get(i), part);
                if (v < 0.9) v = Math.min(0.899, v + people.get(i).lift);
                if (v - less > best[i]) { best[i] = v - less; parts[i] = part[0]; }
            }
        }
        List<Hit> out = new ArrayList<>();
        for (int i = 0; i < best.length; i++) if (best[i] >= MAYBE) out.add(new Hit(i, best[i], parts[i]));
        Collections.sort(out, (a, b) -> a.score != b.score ? Double.compare(b.score, a.score) : Integer.compare(a.index, b.index));
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    /** True when the best one can be used without asking. */
    static boolean sure(List<Hit> hits) {
        if (hits.isEmpty()) return false;
        Hit top = hits.get(0);
        if (top.score < SURE) return false;
        for (Hit h : hits) {
            if (h == top) continue;
            // Someone with the same name further on ("S Lakshmi" next to "Lakshmi") is only a rival when just as good.
            // So is anyone, once it's written or sounds the same.
            boolean close = top.score >= 0.9 || String.valueOf(top.part).equals(h.part);
            if (top.score - h.score < (close ? 0.006 : LEAD)) return false;
        }
        return true;
    }

    static String tidy(String s) {
        return Fuzzy.normalize(s).replaceAll("^(?:(?:my|to|the|with|for|a|an) )+(?=.)", "").replaceAll("'s$", "").replaceAll("'", "")
                .replaceAll(" (please|now|on whatsapp|on phone)$", "").trim();
    }

    // ------------------------------------------------------------------ spelling a name out

    private static final Map<String, String> LETTERS = new HashMap<>();
    static {
        String[] all = ("a:a,ay,hey,eh b:b,be,bee,bi c:c,see,sea,si d:d,dee,di e:e,ee f:f,ef,eff g:g,gee,ji h:h,aitch,hech,etch,age i:i,eye,ai j:j,jay,je "
                + "k:k,kay,ke,ok,okay,key l:l,el,ell m:m,em,am n:n,en,yen,and,an,in o:o,oh,owe p:p,pee,pea,pi q:q,queue,cue,kyu r:r,are,aar,ar s:s,ess,yes,es,as "
                + "t:t,tea,tee,ti,di u:u,you,yu v:v,we,vee,vi w:w,double,dabbu x:x,ex,axe y:y,why,vai z:z,zed,zee,jed").split(" ");
        for (String one : all) for (String said : one.substring(2).split(",")) if (!LETTERS.containsKey(said)) LETTERS.put(said, one.substring(0, 1));
    }

    /** "k a t i n" and "ke a ti i n" give "katin". Null when it isn't letters. */
    static String spelled(String said) {
        String[] w = said.split(" ");
        if (w.length < 3) return null;
        StringBuilder b = new StringBuilder();
        int single = 0;
        for (int i = 0; i < w.length; i++) {
            if (w[i].length() == 1 && Character.isLetter(w[i].charAt(0))) { single++; b.append(w[i]); continue; }
            if (w[i].equals("double") && i + 1 < w.length && LETTERS.containsKey(w[i + 1])) { String l = LETTERS.get(w[++i]); b.append(l).append(l); single++; continue; }
            String l = LETTERS.get(w[i]);
            if (l == null) return null;
            b.append(l);
        }
        return single * 2 >= w.length ? b.toString() : null;
    }

    // ------------------------------------------------------------------ answering "Did you mean…?"

    private static final String[] ORDER = {"first", "second", "third", "fourth", "fifth", "sixth"};

    /** What someone said back. pick is -1 when they didn't choose from the list. */
    static final class Answer {
        boolean yes, no;
        int pick = -1;
        String name = "";                   // "no, Kathir": the name after it
    }

    private static final java.util.regex.Pattern YES = java.util.regex.Pattern.compile(
            "^(?:yes|yeah|yep|yup|ya|yah|sure|i am sure|i'm sure|yes i am sure|yes i'm sure|ok|okay|correct|right|that's right|that one|this one|go ahead|do it|confirm|haan|ha|han|haan ji|haanji|sahi|aama|ama|seri|sari|"
                    + "call|call him|call her|call them|call now|yes call|yes please|please|send|send it|go|now)(?: (?:yes|yeah|sure|please|now|call|correct|right|okay|ok|him|her|do it|go ahead))*$");
    private static final java.util.regex.Pattern NO = java.util.regex.Pattern.compile(
            "^(?:no|nope|nah|not (?:him|her|that|this)(?: one)?|wrong (?:person|one|contact|name|number)|wrong|someone else|somebody else|not that person|nahi|nahin|illa|illai|vendam)(?: no)*(?: (?:it's|its|it is|i said|i meant|i mean|call|text|message))?(?: (.+))?$");

    /** names are the people on offer, in order. */
    static Answer answer(String said, List<Entry> names) {
        Answer a = new Answer();
        String t = Fuzzy.normalize(said);
        java.util.regex.Matcher m;
        if (YES.matcher(t).matches()) { a.yes = true; return a; }
        String bare = t.replaceAll("^(?:the|number|option|pick|choose|call|tap|yes) ", "").replaceAll(" (?:one|please)$", "");
        for (int i = 0; i < ORDER.length; i++) if (bare.equals(ORDER[i]) && i < names.size()) { a.pick = i; return a; }
        if (names.size() > 1 || t.matches("(number|option) .*|1|one|won")) {
            int k = Fuzzy.number(bare);
            if (k >= 1 && k <= names.size()) { a.pick = k - 1; return a; }
        }
        if ((m = NO.matcher(t)).matches()) {
            a.no = true;
            if (m.group(1) != null) a.name = m.group(1).trim();
            return a;
        }
        String s = tidy(t.replaceAll("^(?:yes|yeah|call|text|message|it's|i meant|i said) ", "")), key = sound(s);
        double best = 0.78, second = 0;
        for (int i = 0; i < names.size(); i++) {
            double v = score(s, key, names.get(i));
            if (v > best) { second = best; best = v; a.pick = i; } else second = Math.max(second, v);
        }
        if (a.pick >= 0 && best - second < 0.02) a.pick = -1;        // both fit just as well
        return a;
    }

    static List<String> list(String... s) { return Arrays.asList(s); }
}
