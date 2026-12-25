package com.talkpoint;

import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * What Talkpoint still does while the phone is locked: only what anyone holding the phone could do without unlocking it, such
 * as the torch, the volume, the music, the time, a timer, answering a call, moving about on the lock screen, and calling for
 * help. It can call people, read notes out loud and show what's on the phone, so without this it would be a way around the lock.
 *
 * Whatever isn't known to be harmless waits. With the voice lock on, the voice has been checked by then, and everything works.
 *
 * [feature: lock guard] Plain Java, so it can be tested on a computer.
 */
final class Locked {

    private static final Pattern STOP = Pattern.compile("(?:no|nope|stop|stop it|stop talking|stop reading|cancel|cancel it|cancel that|wait|never mind|don't|leave it|ruko|nahi)");
    /** 112 works everywhere. The others are India's own lines for police, fire, ambulance, women, children and roads, and other countries' main ones. */
    private static final Pattern HELP = Pattern.compile("112|100|101|102|108|181|1091|1098|1033|1073|911|999|000|110|119|120|995");
    private static final Pattern HELPERS = Pattern.compile("(?:the |an |a )?(?:police|ambulance|fire brigade|fire service|fire department|fire engine|emergency|emergency services?|emergency number|emergency line|emergency help)");
    private static final String[] DIGITS = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine"};

    private Locked() {}

    /** screen: only moves about on the screen or uses the phone's own buttons. last: what was done before, for "again". */
    static boolean fine(String said, String last, Predicate<String> screen, OneShot.World w) { return fine(said, last, screen, w, 0); }

    private static boolean fine(String said, String last, Predicate<String> screen, OneShot.World w, int deep) {
        if (said == null || deep > 3) return false;
        if (STOP.matcher(Fuzzy.normalize(said)).matches()) return true;
        OneShot o = OneShot.parse(said, w);
        if (o == null) return OneShot.everyday(said) || screen.test(said);              // everyday: the torch, timers and alarms
        switch (o.kind) {
            case MEDIA: case SEEK: case VOLUME: case RINGER: case BRIGHTNESS: case PANIC: case INFO: case REMIND: case NOTHING: return true;
            case ZOOM: return true;                                                      // [feature: zoom]
            case REMOTE: return !o.app.equals("pair") && !o.app.equals("forget");        // [feature: tv and fan remote] anybody in the room could press those buttons too
            case CALL: return help(o.who, true) != null;
            case RECORD_STOP: return o.text.isEmpty();                                   // [feature: record action] it may end there, but a name waits: another recording could have it
            case AGAIN: return fine(last, null, screen, w, deep + 1);
            case STEPS:
                if (o.steps == null || o.steps.isEmpty()) return false;
                for (String s : o.steps) if (!fine(s, null, screen, w, deep + 1)) return false;
                return true;
            default: return false;
        }
    }

    /** The number to call for help, "112" for "one one two", or null when it's somebody else. words: "an ambulance" counts too. */
    static String help(String who, boolean words) {
        String n = number(who);
        if (HELP.matcher(n).matches()) return n;
        return words && HELPERS.matcher(Fuzzy.normalize(String.valueOf(who))).matches() ? "112" : null;
    }

    private static String number(String who) {
        String t = " " + Fuzzy.normalize(String.valueOf(who)) + " ";
        for (int i = 0; i < DIGITS.length; i++) t = t.replace(" " + DIGITS[i] + " ", " " + i + " ").replace(" " + DIGITS[i] + " ", " " + i + " ");
        t = t.replaceAll(" double (\\d) ", " $1 $1 ");
        return t.replace(" ", "");
    }
}
