package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * A test driven from the computer. While one is running, nothing leaves the phone: no message, call,
 * reminder or sound. Each run has an id and ends by itself after ten minutes, and everything it
 * scheduled carries that id, so ending the run removes exactly that and nothing of the person's.
 *
 * Everything held back is written to a ledger, so a test can check that something was NOT done.
 */
final class TestRun {

    static final long LEASE_MS = 10 * 60_000;
    private static volatile boolean loaded;
    private static volatile String id = "";
    private static volatile long until;          // clock time

    private TestRun() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("test_run", Context.MODE_PRIVATE); }

    private static void load(Context c) {
        if (loaded) return;
        id = prefs(c).getString("id", "");
        until = prefs(c).getLong("until", 0);
        loaded = true;
    }

    static void begin(Context c, String run) {
        load(c);
        id = run;
        until = System.currentTimeMillis() + LEASE_MS;
        prefs(c).edit().putString("id", id).putLong("until", until).commit();
        ledger(c, "begin", "lease " + LEASE_MS / 60_000 + " min");
    }

    /** Ten more minutes for a long run that is still going. */
    static void renew(Context c) {
        load(c);
        if (id.isEmpty()) return;
        until = System.currentTimeMillis() + LEASE_MS;
        prefs(c).edit().putLong("until", until).commit();
    }

    static void end(Context c, String why) {
        load(c);
        if (id.isEmpty()) return;
        ledger(c, "end", why);
        id = "";
        until = 0;
        prefs(c).edit().clear().commit();
    }

    static String id(Context c) { load(c); return id; }

    static long until(Context c) { load(c); return until; }

    /** The same as active, for places that have no context. Known once anything has asked active(). */
    static boolean on() { return loaded && !id.isEmpty() && System.currentTimeMillis() < until; }

    /** True while a run is on and its lease hasn't run out. */
    static boolean active(Context c) { load(c); return !id.isEmpty() && System.currentTimeMillis() < until; }

    /** A run that was never ended (the cable came out, the script stopped). */
    static boolean expired(Context c) { load(c); return !id.isEmpty() && System.currentTimeMillis() >= until; }

    /** The one gate in front of everything that sends, calls, rings or speaks. True means: don't do it. */
    static boolean held(Context c, String what, String detail) {
        if (!active(c)) return false;
        ledger(c, "held " + what, detail);
        return true;
    }

    static void ledger(Context c, String what, String detail) {
        String line = "LEDGER run=" + (id.isEmpty() ? "none" : id) + " " + what + " | " + detail.replace('\n', ' ');
        Log.i(TalkService.TAG, line);
        File dir = c.getExternalFilesDir(null);
        if (dir == null) return;
        File f = new File(dir, "test-ledger.txt");
        try (FileOutputStream out = new FileOutputStream(f, f.length() < 200_000)) {
            out.write((new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date()) + " " + line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (java.io.IOException e) { Log.w(TalkService.TAG, "ledger: " + e); }
    }
}
