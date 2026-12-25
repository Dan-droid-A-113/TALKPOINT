package com.talkpoint;

import android.content.Context;

/**
 * Keeps words out of the phone's own log. What was said, who's in the contacts and what messages say doesn't belong there:
 * the maker's log tools and bug reports can read it.
 *
 * During a test run from the computer the words are there, because the tests look for them and are made up. To find out what
 * went wrong in real use, "Detailed log" in Controls writes them too, until it's switched off again. What's said in a call never is.
 */
final class Private {

    static final String PREF = "detailed_log";
    private static volatile boolean detailed;

    private Private() {}

    static void load(Context c) { detailed = c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).getBoolean(PREF, false); }

    static void detailed(Context c, boolean on) { c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply(); detailed = on; }

    /** The words themselves may go into the log. */
    static boolean open() { return detailed || TestRun.on(); }

    /** They'd go there only because of "Detailed log", and not for a test. */
    static boolean real() { return detailed && !TestRun.on(); }

    /** For the log: the words when that's allowed, or else only how many there are. */
    static String of(Object words) { return open() || words == null ? String.valueOf(words) : count(words); }

    /** Only how many there are. */
    static String count(Object words) {
        String s = String.valueOf(words).trim();
        int n = s.isEmpty() ? 0 : s.split("\\s+").length;
        return "‹" + n + (n == 1 ? " word›" : " words›");
    }
}
