package com.talkpoint;

import java.util.Locale;

/** Text clean-up and loose matching between what was said and what is on screen. */
final class Fuzzy {
    private Fuzzy() {}

    private static final String[] ONES = {"zero", "one", "two", "three", "four", "five", "six",
            "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
            "sixteen", "seventeen", "eighteen", "nineteen"};
    private static final String[] TENS = {"", "", "twenty", "thirty", "forty", "fifty", "sixty",
            "seventy", "eighty", "ninety"};

    static String normalize(String s) {
        if (s == null) return "";
        s = s.toLowerCase(Locale.ROOT).replace('’', '\'');
        s = s.replaceAll("[^a-z0-9' ]+", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /** Turns "twenty three", "number 7", "no. 4" or a lone sound-alike ("to", "for") into a number, else -1. */
    static int number(String t) {
        t = t.replaceFirst("^(number|no|item|choice|option) ", "");
        if (t.matches("\\d{1,3}")) return Integer.parseInt(t);
        switch (t) {
            case "won": return 1;
            case "to": case "too": return 2;
            case "tree": case "free": return 3;
            case "for": case "fore": return 4;
            case "ate": return 8;
        }
        String[] w = t.split(" ");
        if (w.length == 0 || w.length > 2) return -1;
        int tens = -1;
        for (int i = 2; i < TENS.length; i++) if (TENS[i].equals(w[0])) tens = i * 10;
        if (tens > 0) {
            if (w.length == 1) return tens;
            for (int i = 1; i < 10; i++) if (ONES[i].equals(w[1])) return tens + i;
            return -1;
        }
        if (w.length == 1) for (int i = 0; i < ONES.length; i++) if (ONES[i].equals(w[0])) return i;
        return -1;
    }

    /** 0..1: how well a spoken name matches a label on screen. */
    static double score(String spoken, String label) {
        if (label != null && label.length() > 1000) label = label.substring(0, 1000);             // a page can have whole books in one piece
        String q = normalize(spoken), l = normalize(label);
        if (q.isEmpty() || l.isEmpty()) return 0;
        if (q.equals(l)) return 1.0;
        // Whole words of the spoken name inside a longer label ("send" in "send message").
        if ((" " + l + " ").contains(" " + q + " ")) {
            double lengthPenalty = Math.min(0.25, (l.length() - q.length()) / 120.0);
            return 0.93 - lengthPenalty;
        }
        // Compare against every run of words in the label with the same word count.
        String[] lw = l.split(" ");
        int n = q.split(" ").length;
        double best = ratio(q, l);
        for (int i = 0; i + n <= lw.length; i++) {
            StringBuilder sb = new StringBuilder();
            for (int j = i; j < i + n; j++) sb.append(j > i ? " " : "").append(lw[j]);
            best = Math.max(best, ratio(q, sb.toString()) - (lw.length > n ? 0.05 : 0));
        }
        return best;
    }

    static double ratio(String a, String b) {
        int max = Math.max(a.length(), b.length());
        if (max == 0) return 1;
        return 1.0 - (double) levenshtein(a, b) / max;
    }

    static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }
}
