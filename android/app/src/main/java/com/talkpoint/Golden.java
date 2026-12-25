package com.talkpoint;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The fixed set of sentences in assets/golden.txt, and what each has to be understood as. Run on the
 * computer before every build, which stops if one is understood differently, and on the phone from
 * the Controls screen. People and apps are made up, so the result never depends on whose phone it is.
 *
 * "sentence => what it means". A line starting with "+" leans on the line before it.
 */
final class Golden {

    private static final Set<String> PEOPLE = new HashSet<>(Arrays.asList("dad", "mum", "mom", "arjun", "sunita", "sunita rao", "priya", "rahul", "papa", "amma", "meera"));
    private static final Set<String> APPS = new HashSet<>(Arrays.asList("youtube", "settings", "camera", "calculator", "spotify", "whatsapp", "subway surfers", "clock", "chess"));
    private static final Set<String> SIMPLE = new HashSet<>(Arrays.asList("go back", "go home", "scroll down", "open settings", "open youtube", "open camera", "take screenshot",
            "volume up", "lock phone", "tap bluetooth", "open whatsapp", "type hello", "open calculator"));

    static final OneShot.World WORLD = new OneShot.World() {
        @Override public double person(String n) { return PEOPLE.contains(Fuzzy.normalize(n).replaceAll("^(my|to) ", "").replaceAll("'s$", "")) ? 1 : 0.3; }
        @Override public String app(String n) { return APPS.contains(n) ? n : null; }
        @Override public boolean command(String s) { return SIMPLE.contains(Fuzzy.normalize(s)); }
        @Override public List<String> shortcut(String s) { return s.equals("good night") ? Arrays.asList("torch off", "go home") : null; }
        @Override public boolean picks() { return true; }                    // [feature: select several]
    };

    static final class Result {
        int right, all;
        long nanos;                                 // all of it, understanding only
        final List<String> wrong = new ArrayList<>();
        long micros() { return all == 0 ? 0 : nanos / 1000 / all; }
    }

    static Result run(BufferedReader in) throws IOException {
        Result r = new Result();
        Follow f = new Follow();
        long now = 0;
        for (String line; (line = in.readLine()) != null; ) {
            if (line.trim().isEmpty() || line.startsWith("#")) continue;
            String[] w = line.split("\\s*=>\\s*", 2);
            boolean more = w[0].startsWith("+");
            String said = more ? w[0].substring(1).trim() : w[0];
            if (!more) f.clear();
            now += 1000;
            long t = System.nanoTime();
            String full = f.full(said, now, () -> false);
            OneShot o = OneShot.parse(full == null ? said : full, WORLD);
            r.nanos += System.nanoTime() - t;
            if (o != null) { f.did(o, now); if (!o.who.isEmpty() && o.kind != OneShot.Kind.VOLUME) f.person(o.who, now); }
            r.all++;
            if (String.valueOf(o).equals(w[1].trim())) r.right++;
            else r.wrong.add(said + "\n   should be: " + w[1].trim() + "\n   is:        " + o);
        }
        return r;
    }

    /** On the computer: java -cp … com.talkpoint.Golden golden.txt. Ends with 1 when a sentence is wrong. */
    public static void main(String[] a) throws IOException {
        Result r;
        try (BufferedReader in = java.nio.file.Files.newBufferedReader(java.nio.file.Paths.get(a[0]))) { r = run(in); }
        for (String w : r.wrong) System.out.println(w);
        System.out.println("sentences: " + r.right + " of " + r.all + " right");
        System.exit(r.wrong.isEmpty() ? 0 : 1);
    }
}
