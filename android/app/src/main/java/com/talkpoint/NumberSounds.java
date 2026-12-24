package com.talkpoint;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * [feature: numbers heard better] While numbers are on the screen: which number was meant, from what the recognizer made of it.
 *
 * A number said alone is the hardest thing for a recognizer: it's over in a quarter of a second and nothing around it
 * helps. Measured on this phone with three Indian voices, "tap one" came back as "that one", "tap five" as "that file",
 * "nine" as "n", "tap ten" as "captain". On a screen full of numbers those can hardly mean anything else.
 *
 * Every word here was really heard that way or sounds the same. No Android classes, so it can be tested on a computer.
 */
final class NumberSounds {

    /** sure: do it. Otherwise it's worth asking "6?" but not worth pressing something. */
    static final class Guess {
        final int number;
        final boolean sure;
        Guess(int n, boolean s) { number = n; sure = s; }
        @Override public String toString() { return number + (sure ? "" : "?"); }
    }

    /** What "tap" turns into. The first ones say it clearly; the others are ordinary words too. */
    private static final String CLEAR = " tap tab tag tape taps tapped click press select choose pick number numbers no hit touch dap gap cap chap step tapping tep teb deb dab ";
    private static final String MAYBE = " that the there this death depth dad chat map cup up top type tip stop thats dead debt that's had bad step's tab's at thap ";

    /** Sounds the same as the number, or is it. */
    private static final Map<String, Integer> SAME = new HashMap<>();
    /** Close. Only counts right after a clear "tap", or when a number is expected. */
    private static final Map<String, Integer> CLOSE = new HashMap<>();
    static {
        add(SAME, 1, "one won 1 van wan vun"); add(CLOSE, 1, "on want bun went when well v world");
        add(SAME, 2, "two to too 2 tu tuu t2 tool"); add(CLOSE, 2, "do toh dhoo du tooth");
        add(SAME, 3, "three tree free 3 thi thre thri"); add(CLOSE, 3, "thee teen fee threw through");
        add(SAME, 4, "four for fore 4 foe foor"); add(CLOSE, 4, "far per poor pour full port char");
        add(SAME, 5, "five 5 file fife fibe hive"); add(CLOSE, 5, "fine pi pie bhai by fight wife fire life nice panch");
        add(SAME, 6, "six 6 sick sics sicks sixth sex"); add(CLOSE, 6, "says say saks ics its it is sis six's");
        add(SAME, 7, "seven 7 sevan sevin savan"); add(CLOSE, 7, "heaven savam saving saven seventh save");
        add(SAME, 8, "eight 8 ate aid eighth"); add(CLOSE, 8, "a age hey hay egg eat hate ace edge aate");
        add(SAME, 9, "nine 9 nain nein"); add(CLOSE, 9, "n line mine nice wine night none known");
        add(SAME, 10, "ten 10"); add(CLOSE, 10, "then den tin pen than tent hen ken");
        add(SAME, 11, "eleven 11 leven elevan"); add(CLOSE, 11, "leban label levan 7-eleven");
        add(SAME, 12, "twelve 12 twell"); add(CLOSE, 12, "twelfth dwell");
        String[] teens = {"thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"};
        for (int i = 0; i < teens.length; i++) { add(SAME, 13 + i, teens[i] + " " + (13 + i)); }
        add(SAME, 20, "twenty 20"); add(CLOSE, 20, "plenty prevent");
    }
    /** "tap" and the number run together. */
    private static final Map<String, Integer> WHOLE = new HashMap<>();
    static {
        add(WHOLE, 2, "tattoo taptu"); add(WHOLE, 3, "depthy tapti"); add(WHOLE, 6, "depthics tactics tapsix"); add(WHOLE, 10, "captain captin tapten");
    }

    private static void add(Map<String, Integer> m, int n, String words) { for (String w : words.split(" ")) m.put(w, n); }

    private NumberSounds() {}

    /**
     * heard: the recognizer's guesses, best first. most: the highest number on the screen. expected: a new set of numbers
     * just appeared, or one was just picked, so a number is what comes next.
     */
    static Guess of(List<String> heard, int most, boolean expected) {
        Guess best = null;
        for (int i = 0; i < heard.size() && i < 5; i++) {
            Guess g = one(heard.get(i), most, expected);
            if (g == null) continue;
            if (g.sure && i < 2) return g;
            if (best == null) best = new Guess(g.number, false);
        }
        return best;
    }

    private static Guess one(String said, int most, boolean expected) {
        String s = Fuzzy.normalize(said).replaceFirst("^(please|okay|ok|hey|um|uh) ", "").replaceFirst(" (please|now|yes)$", "");
        if (s.isEmpty()) return null;
        String[] w = s.split(" ");
        if (w.length > 4) return null;
        if (w.length == 1) {
            int n = fits(number(s, SAME), most);
            if (n > 0) return plain(s) || expected ? new Guess(n, true) : null;        // "for", "to" and "won" are ordinary words as well
            n = fits(number(s, WHOLE), most);
            if (n > 0) return new Guess(n, false);
            n = fits(number(s, CLOSE), most);
            return n > 0 && expected ? new Guess(n, false) : null;
        }
        String first = " " + w[0] + " ", rest = s.substring(w[0].length() + 1);
        boolean clear = CLEAR.contains(first), maybe = MAYBE.contains(first);
        if (!clear && !maybe) {
            int n = fits(number(s, SAME), most);                          // "twenty three"
            return n > 0 ? new Guess(n, true) : null;
        }
        if (rest.startsWith("number ")) rest = rest.substring(7);
        int n = fits(number(rest, SAME), most);
        if (n > 0) return new Guess(n, clear || expected);
        n = fits(number(rest, CLOSE), most);
        if (n > 0) return clear ? new Guess(n, expected) : expected ? new Guess(n, false) : null;
        if (clear && rest.matches("the team|the teen") && most >= 15) return new Guess(15, false);
        if (expected && s.matches("that s it|thats it")) return most >= 6 ? new Guess(6, false) : null;
        return null;
    }

    /** A real number word or digits, not a word that only sounds like one. */
    private static boolean plain(String s) { return s.matches("\\d{1,3}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty"); }

    private static int number(String s, Map<String, Integer> from) {
        Integer x = from.get(s);
        if (x != null) return x;
        if (from != SAME) return s.contains(" ") && from == CLOSE && s.equals("save him") ? 7 : -1;
        int n = Fuzzy.number(s);
        if (n > 0) return n;
        if (s.matches("20[2-9]\\d")) return Integer.parseInt(s.substring(2));       // "tap 23" as a year
        String[] w = s.split(" ");
        if (w.length == 2) {                                                        // "twenty tree"
            int tens = Fuzzy.number(w[0]);
            Integer ones = SAME.get(w[1]);
            if (tens >= 20 && tens % 10 == 0 && ones != null && ones < 10) return tens + ones;
        }
        return -1;
    }

    /** "forty" with only 20 numbers on the screen was "fourteen". */
    private static int fits(int n, int most) {
        if (n < 1) return -1;
        if (n <= most) return n;
        if (n >= 30 && n <= 90 && n % 10 == 0 && n / 10 + 10 <= most) return n / 10 + 10;
        return -1;
    }
}
