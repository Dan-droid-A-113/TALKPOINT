package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * People nothing is sent to without a clear yes. Teachers, doctors and the like are recognised by how
 * they're saved in the contacts ("Prof. Rao", "Meena ma'am"); anyone else can be added or taken off by voice.
 */
final class Important {

    static final String STORE = "important_people";
    private static final Pattern TITLE = Pattern.compile(".*\\b(prof|professor|sir|ma'?am|madam|mam|miss|teacher|hod|dean|principal|warden|coordinator|lecturer|faculty|dr|doctor|boss|manager|hr|office|landlord)\\b.*");

    private Important() {}

    private static SharedPreferences store(Context c) { return c.getSharedPreferences(STORE + (TestRun.active(c) ? "_test" : ""), Context.MODE_PRIVATE); }

    static boolean is(Context c, String name) {
        if (name == null || name.isEmpty() || !Features.on(c, Features.IMPORTANT)) return false;
        String said = store(c).getString(name, null);
        return said != null ? said.equals("yes") : title(name);
    }

    static boolean title(String name) { return TITLE.matcher(Fuzzy.normalize(Contacts.latin(name))).matches(); }

    static void set(Context c, String name, boolean on) {
        if (on == title(name)) store(c).edit().remove(name).apply();        // that's already how it is
        else store(c).edit().putString(name, on ? "yes" : "no").apply();
    }

    /** The ones the person decided about. */
    static Map<String, Boolean> chosen(Context c) {
        Map<String, Boolean> out = new TreeMap<>();
        for (Map.Entry<String, ?> e : store(c).getAll().entrySet()) out.put(e.getKey(), "yes".equals(e.getValue()));
        return out;
    }

    static void forgetTests(Context c) { c.getSharedPreferences(STORE + "_test", Context.MODE_PRIVATE).edit().clear().apply(); }
}
