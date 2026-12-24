package com.talkpoint;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * When Talkpoint's microphone went on and off, and why. A line is only written when that changes, so
 * it costs nothing while listening. Only times and reasons are kept, never anything that was said.
 */
final class MicLog {

    private static final int KEEP = 200;
    private static volatile String last = "";               // "on|listening"
    private static volatile long since;                     // clock time of the last change

    private MicLog() {}

    static void on(Context c, String why) { note(c, true, why); }
    static void off(Context c, String why) { note(c, false, why); }

    static boolean isOn() { return last.startsWith("on|"); }
    static String why() { int i = last.indexOf('|'); return i < 0 ? "" : last.substring(i + 1); }
    static long since() { return since; }

    private static synchronized void note(Context c, boolean on, String why) {
        String now = (on ? "on|" : "off|") + why;
        if (now.equals(last)) return;
        last = now;
        since = System.currentTimeMillis();
        String line = new SimpleDateFormat("d MMM HH:mm:ss", Locale.ENGLISH).format(new Date(since)) + "  " + (on ? "ON   " : "OFF  ") + why;
        Log.i(TalkService.TAG, "MIC " + (on ? "ON " : "OFF ") + why);
        File f = file(c);
        try {
            List<String> old = f.length() > 14_000 ? read(c, KEEP / 2) : null;      // keep the newest half
            try (FileOutputStream out = new FileOutputStream(f, old == null)) {
                if (old != null) { Collections.reverse(old); for (String l : old) out.write((l + "\n").getBytes(StandardCharsets.UTF_8)); }
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) { Log.w(TalkService.TAG, "microphone log: " + e); }
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "microphone-log.txt"); }

    /** Newest first. */
    static List<String> read(Context c, int max) {
        List<String> all = new ArrayList<>();
        try (java.io.BufferedReader r = java.nio.file.Files.newBufferedReader(file(c).toPath())) { for (String l; (l = r.readLine()) != null; ) if (!l.isEmpty()) all.add(l); }
        catch (IOException | java.io.UncheckedIOException ignored) {}
        Collections.reverse(all);
        return new ArrayList<>(all.subList(0, Math.min(max, all.size())));
    }
}
