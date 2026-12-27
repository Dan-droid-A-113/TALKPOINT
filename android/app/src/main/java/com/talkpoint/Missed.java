package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Sentences Talkpoint didn't understand, or got wrong and was told so. They stay on this phone until
 * the person copies or clears them. As text they have the same form as assets/golden.txt, so one can
 * go straight into the fixed set that every build is checked against.
 */
final class Missed {

    private static final String PREF = "missed";
    private static final int KEEP = 40;

    private Missed() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE); }

    /** what is what Talkpoint made of it, or "" for nothing. */
    static void add(Context c, String said, String what) {
        if (TestRun.active(c) || said == null || said.trim().isEmpty()) return;
        String line = (said + "\t" + (what == null ? "" : what)).replace('\n', ' ');
        List<String> all = lines(c);
        all.removeIf(l -> l.startsWith(said.replace('\n', ' ') + "\t"));
        all.add(0, line);
        while (all.size() > KEEP) all.remove(all.size() - 1);
        prefs(c).edit().putString(PREF, String.join("\n", all)).apply();
    }

    private static List<String> lines(Context c) {
        List<String> out = new ArrayList<>();
        for (String l : prefs(c).getString(PREF, "").split("\n")) if (!l.isEmpty()) out.add(l);
        return out;
    }

    /** {said, what was done} newest first. */
    static List<String[]> list(Context c) {
        List<String[]> out = new ArrayList<>();
        for (String l : lines(c)) { String[] w = l.split("\t", 2); out.add(new String[] {w[0], w.length > 1 ? w[1] : ""}); }
        return out;
    }

    static void clear(Context c) { prefs(c).edit().remove(PREF).apply(); new File(c.getExternalFilesDir(null), "missed.txt").delete(); }

    /** Ready to paste. Also left as a file that the test script picks up over the cable, except before Android 11, where other apps could read it. */
    static String export(Context c) {
        StringBuilder b = new StringBuilder("# Fill in what each should mean, then put it in golden.txt\n");
        for (String[] m : list(c)) b.append(m[0]).append(" => ").append(m[1].isEmpty() ? "?" : "? (it did: " + m[1] + ")").append('\n');
        if (android.os.Build.VERSION.SDK_INT >= 30) try (FileOutputStream out = new FileOutputStream(new File(c.getExternalFilesDir(null), "missed.txt"))) { out.write(b.toString().getBytes(StandardCharsets.UTF_8)); }
        catch (IOException ignored) {}
        return b.toString();
    }
}
