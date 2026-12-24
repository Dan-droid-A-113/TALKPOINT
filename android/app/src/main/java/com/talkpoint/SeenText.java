package com.talkpoint;

import java.util.ArrayList;
import java.util.List;

/**
 * What the text reader saw on the screen, and where. Finds the words someone wants to tap among them.
 *
 * [feature: text reader] Plain Java, so it can be tested on a computer.
 */
final class SeenText {

    static final class Word {
        final String text;
        final int l, t, r, b;
        Word(String x, int l, int t, int r, int b) { text = x; this.l = l; this.t = t; this.r = r; this.b = b; }
    }

    static final class Line {
        final List<Word> words = new ArrayList<>();
        final int part;                                 // which block of text it's in
        Line(int p) { part = p; }
        String text() { StringBuilder s = new StringBuilder(); for (Word w : words) s.append(s.length() == 0 ? "" : " ").append(w.text); return s.toString(); }
    }

    static final class Hit {
        final String text;
        final int l, t, r, b;
        final double score;
        Hit(String x, int l, int t, int r, int b, double s) { text = x; this.l = l; this.t = t; this.r = r; this.b = b; score = s; }
        int x() { return (l + r) / 2; }
        int y() { return (t + b) / 2; }
        @Override public String toString() { return "'" + text + "' at " + x() + "," + y() + " " + Math.round(score * 100) + "%"; }
    }

    private SeenText() {}

    /** Numbers as figures: "level three" is written "LEVEL 3" on the button. A lone "l" or "o" is how a reader sees 1 and 0. */
    static String plain(String s) {
        StringBuilder b = new StringBuilder();
        for (String w : Fuzzy.normalize(s).split(" ")) {
            int n = w.matches("to|too|for|fore|ate|won|free|tree") ? -1 : Fuzzy.number(w);
            b.append(b.length() == 0 ? "" : " ").append(n >= 0 ? String.valueOf(n) : w);
        }
        return b.toString();
    }

    /** The places where these words stand, the best first. More than one means that it can't be told which is meant. */
    static List<Hit> find(String wanted, List<Line> lines) {
        String q = plain(wanted).replaceAll("(^| )(?:the|a|an) (?=\\S)", "$1");
        List<Hit> all = new ArrayList<>();
        if (q.isEmpty()) return all;
        int n = q.split(" ").length;
        for (Line line : lines) {
            Hit best = null;
            int have = line.words.size();
            for (int k = Math.max(1, n - 1); k <= n + 1; k++) for (int i = 0; i + k <= have; i++) {
                StringBuilder s = new StringBuilder();
                int l = Integer.MAX_VALUE, t = Integer.MAX_VALUE, r = 0, b = 0;
                for (int j = i; j < i + k; j++) {
                    Word w = line.words.get(j);
                    s.append(j > i ? " " : "").append(w.text);
                    l = Math.min(l, w.l); t = Math.min(t, w.t); r = Math.max(r, w.r); b = Math.max(b, w.b);
                }
                String x = plain(s.toString());
                double v = x.equals(q) ? 1 : x.replace(" ", "").equals(q.replace(" ", "")) ? 0.97 : q.length() < 4 ? 0 : Fuzzy.ratio(x, q);
                if (v < 0.78) continue;
                if (k < have) v -= 0.04 * Math.min(4, have - k);      // a button usually has a line to itself
                if (best == null || v > best.score) best = new Hit(s.toString(), l, t, r, b, v);
            }
            if (best != null && best.score >= 0.7) all.add(best);
        }
        all.sort((a, b) -> Double.compare(b.score, a.score));
        List<Hit> out = new ArrayList<>();
        for (Hit h : all) if (h.score >= all.get(0).score - 0.05 && out.size() < 9) out.add(h);
        return out;
    }

    /** Everything it saw, in reading order, short enough to show and to say. */
    static String all(List<Line> lines, int most) {
        StringBuilder s = new StringBuilder();
        int part = -1;
        for (Line l : lines) {
            String x = l.text().trim();
            if (x.isEmpty()) continue;
            if (s.length() > 0) s.append(l.part != part ? (s.charAt(s.length() - 1) == '.' ? " " : ". ") : " ");
            part = l.part;
            s.append(x);
            if (s.length() > most) return s.substring(0, s.lastIndexOf(" ", most)).trim() + "…";
        }
        return s.toString();
    }
}
