package com.talkpoint;

import android.content.Context;

/**
 * Keeps words out of the phone's own log. What was said, who's in the contacts and what messages say doesn't belong there:
 * the maker's log tools and bug reports can read it.
 *
 * During a test run from the computer the words are there, because the tests look for them and are made up. To find out what
 * went wrong in real use, "Detailed log" in Controls writes them too, for two days or until it's switched off again. What's said in a call never is.
 */
final class Private {

    static final String PREF = "detailed_log";
    private static final String SINCE = "detailed_log_since";
    private static final long LASTS = 48 * 3600_000L;              // it's easily forgotten
    private static volatile long until;                             // so long the words go into the log. 0: they don't

    private Private() {}

    /** Reads the switch. True while it's on: after two days it goes off by itself, also when Talkpoint runs on. */
    static boolean load(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE);
        long since = p.getLong(SINCE, 0), now = System.currentTimeMillis();
        if (!p.getBoolean(PREF, false)) until = 0;
        else if (since == 0 || since > now) detailed(c, true);
        else if (now - since > LASTS) detailed(c, false);
        else until = since + LASTS;
        return on();
    }

    static void detailed(Context c, boolean on) {
        long now = System.currentTimeMillis();
        c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).edit().putBoolean(PREF, on).putLong(SINCE, on ? now : 0).apply();
        until = on ? now + LASTS : 0;
    }

    private static boolean on() { long u = until; return u != 0 && System.currentTimeMillis() < u; }

    /** The words themselves may go into the log. */
    static boolean open() { return on() || TestRun.on(); }

    /** They'd go there only because of "Detailed log", and not for a test. */
    static boolean real() { return on() && !TestRun.on(); }

    /** For the log: the words when that's allowed, or else only how many there are. */
    static String of(Object words) { return open() || words == null ? String.valueOf(words) : count(words); }

    /** Only how many there are. */
    static String count(Object words) {
        String s = String.valueOf(words).trim();
        int n = s.isEmpty() ? 0 : s.split("\\s+").length;
        return "‹" + n + (n == 1 ? " word›" : " words›");
    }
}
