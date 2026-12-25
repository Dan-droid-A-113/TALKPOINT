package com.talkpoint;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Build;
import android.os.SystemClock;
import android.provider.ContactsContract;
import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The names in this phone's contacts, so "message Lakshmi" finds the right person even when the
 * speech recognizer writes "Laxmi" or "Lucksmi". Read on the phone, kept in memory, never sent.
 */
final class Contacts {

    private static final String WHATSAPP_ROW = "vnd.android.cursor.item/vnd.com.whatsapp.profile";

    static final class Person {
        final long id;
        final String name;          // as saved
        final String plain;         // lower case, Latin letters, no emoji
        final String sound;         // how it sounds, roughly
        final Names.Entry entry;
        String phone = "";          // the number to dial: their default one, else mobile, else the first
        final java.util.LinkedHashMap<String, String> phones = new java.util.LinkedHashMap<>();  // every number, with "Mobile", "Home"…
        private int phoneRank = -1;
        String whatsapp = "";       // digits with country code, when WhatsApp knows the person
        long whatsappRow = -1;      // opens the chat directly
        boolean starred;
        int used;                   // how often you've called or messaged them through Talkpoint
        Person(long id, String name) {
            this.id = id;
            this.name = name.trim();
            this.plain = Fuzzy.normalize(latin(name));
            this.sound = sound(plain);
            this.entry = new Names.Entry(plain);
        }
        boolean onWhatsApp() { return whatsappRow >= 0; }
        // The list is read again every few minutes. It's still the same person.
        @Override public boolean equals(Object o) { return o instanceof Person && ((Person) o).id == id; }
        @Override public int hashCode() { return Long.hashCode(id); }
    }

    /** What a spoken name matched. */
    static final class Found {
        Person person;                                      // set only when it can be used without asking
        List<Person> several = Collections.emptyList();     // people it fits equally well, such as two called Asha
        List<Person> options = Collections.emptyList();     // everyone it could be, best first, to ask about
        double score;                                       // of the best one, 0 to 1
        boolean learned;                                    // picked by the person before for these words
        boolean group;                                      // learned: these words are a WhatsApp group, not a contact
        boolean guess() { return person != null && !learned && score < 0.9; }
    }

    private static volatile List<Person> all = Collections.emptyList();
    private static volatile List<Names.Entry> entries = Collections.emptyList();
    private static volatile long loadedAt;
    private static volatile Context app;

    private Contacts() {}

    static boolean allowed(Context c) {
        return c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean ready() { return !all.isEmpty(); }

    /** Everyone's names, to compare them by sound. [feature: second listener] */
    static List<Names.Entry> entries() { return entries; }

    static boolean stale() { return loadedAt == 0 || SystemClock.elapsedRealtime() - loadedAt > 10 * 60_000; }

    /** Reads the contacts. Not for the main thread. */
    static void load(Context c) {
        if (!allowed(c)) { all = Collections.emptyList(); return; }
        loadedAt = SystemClock.elapsedRealtime();
        app = c.getApplicationContext();
        Map<Long, Person> map = new HashMap<>();
        String phone = ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE;
        try (Cursor q = c.getContentResolver().query(ContactsContract.Data.CONTENT_URI,
                new String[] { ContactsContract.Data.CONTACT_ID, ContactsContract.Data.DISPLAY_NAME_PRIMARY,
                        ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, ContactsContract.Data.DATA4,
                        ContactsContract.Data._ID, ContactsContract.Data.STARRED,
                        ContactsContract.Data.DATA2, ContactsContract.Data.IS_SUPER_PRIMARY },
                ContactsContract.Data.MIMETYPE + " IN (?,?)", new String[] { phone, WHATSAPP_ROW }, null)) {
            while (q != null && q.moveToNext()) {
                String name = q.getString(1);
                if (name == null || name.trim().isEmpty()) continue;
                Person p = map.get(q.getLong(0));
                if (p == null) { p = new Person(q.getLong(0), name); map.put(p.id, p); }
                p.starred |= q.getInt(6) == 1;
                String value = q.getString(3) == null ? "" : q.getString(3);
                if (phone.equals(q.getString(2))) {
                    String number = q.getString(4) != null ? q.getString(4) : value;
                    if (number.isEmpty()) continue;
                    int type = q.getInt(7), rank = q.getInt(8) != 0 ? 2 : type == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE ? 1 : 0;
                    boolean had = false;
                    for (String o : p.phones.keySet()) had |= same(o, number);
                    if (!had) p.phones.put(number, type == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE ? "Mobile"
                            : type == ContactsContract.CommonDataKinds.Phone.TYPE_HOME ? "Home" : type == ContactsContract.CommonDataKinds.Phone.TYPE_WORK ? "Work" : "Phone");
                    if (rank > p.phoneRank) { p.phoneRank = rank; p.phone = number; }
                } else if (p.whatsappRow < 0) {
                    p.whatsappRow = q.getLong(5);
                    if (value.endsWith("@s.whatsapp.net")) p.whatsapp = value.replaceAll("@.*", "").replaceAll("\\D", "");
                }
            }
        } catch (RuntimeException e) { Log.w(TalkService.TAG, "contacts: " + e); return; }
        List<Person> list = new ArrayList<>();
        int wa = 0;
        for (Person p : map.values()) if (!p.plain.isEmpty()) { list.add(p); if (p.onWhatsApp()) wa++; }
        list.sort((a, b) -> a.starred != b.starred ? (a.starred ? -1 : 1)
                : a.onWhatsApp() != b.onWhatsApp() ? (a.onWhatsApp() ? -1 : 1) : a.plain.compareTo(b.plain));
        List<Names.Entry> e = new ArrayList<>();
        SharedPreferences used = c.getSharedPreferences(USED, Context.MODE_PRIVATE);
        for (Person p : list) {
            p.used = used.getInt(p.plain, 0);
            p.entry.lift = Math.min(0.04, (p.starred ? 0.02 : 0) + 0.01 * p.used);
            e.add(p.entry);
        }
        synchronized (Contacts.class) { all = list; entries = e; recent.clear(); }
        Log.i(TalkService.TAG, "contacts: " + list.size() + ", on WhatsApp: " + wa);
    }

    /**
     * Names for the speech recognizer to expect. Everyone's first name comes before anyone's full
     * name, so that no one is left out, and people you name often come first.
     * On a OnePlus with Android 15 this makes no difference: the offline recognizer wrote the same words with
     * and without 243 names (64 recordings, 23 Dec 2026). Other phones and engines may use it.
     */
    static ArrayList<String> names(int max) {
        List<Person> order = new ArrayList<>(all);
        order.sort((a, b) -> b.used != a.used ? Integer.compare(b.used, a.used) : 0);
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (int round = 0; round < 2; round++) for (Person p : order) {
            if (out.size() >= max) break;
            String n = latin(p.name).replaceAll("[^\\p{L}' ]+", " ").replaceAll("\\s+", " ").trim();
            if (n.length() < 2) continue;
            String[] w = n.split(" ");
            if (round == 1) { if (w.length > 1 && n.length() <= 30) out.add(n); continue; }
            String first = w[0];
            for (String x : w) if (first.length() < 3) first = x;       // "S Lakshmi kanthan": not the S
            out.add(first.length() < 3 ? n : first);
        }
        return new ArrayList<>(out);
    }

    private static final List<List<String>> FAMILY = Arrays.asList(
            Arrays.asList("dad", "daddy", "papa", "pappa", "appa", "father", "baba", "nanna", "abba"),
            Arrays.asList("mum", "mom", "mummy", "mommy", "amma", "mamma", "maa", "ma", "mother", "ammi"));

    private static final Map<String, Found> recent = new java.util.LinkedHashMap<String, Found>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Found> e) { return size() > 60; }
    };

    static Found find(String spoken) { return find(Collections.singletonList(spoken)); }

    /** Who was meant. heard is every way the speech recognizer wrote the name, its favourite first. */
    static Found find(List<String> heard) {
        String key = String.join("|", heard) + (TestRun.active(app) ? "|test" : "");
        List<Person> people;
        List<Names.Entry> list;
        synchronized (Contacts.class) {
            Found f = recent.get(key);
            if (f != null) return f;
            people = all;
            list = entries;
        }
        Found f = look(heard, people, list);
        synchronized (Contacts.class) { if (people == all) recent.put(key, f); }
        return f;
    }

    private static Found look(List<String> heard, List<Person> people, List<Names.Entry> list) {
        Found f = new Found();
        List<Names.Hit> hits = distinct(Names.find(heard, list, 12), people);
        String s = heard.isEmpty() ? "" : Names.tidy(heard.get(0));
        // Someone saved as "Papa" is still "dad".
        if (hits.isEmpty() || hits.get(0).score < 0.9) for (List<String> group : FAMILY) {
            if (!group.contains(s)) continue;
            for (String other : group) {
                List<Names.Hit> o = distinct(Names.find(Collections.singletonList(other), list, 12), people);
                if (!o.isEmpty() && o.get(0).score >= 0.95 && (hits.isEmpty() || o.get(0).score > hits.get(0).score)) hits = o;
            }
        }
        f.options = new ArrayList<>();
        for (Names.Hit h : hits) if (f.options.size() < 6) f.options.add(people.get(h.index));
        if (!hits.isEmpty()) {
            f.score = hits.get(0).score;
            if (Names.sure(hits)) f.person = f.options.get(0);
            else if (f.score >= 0.9) {
                f.several = new ArrayList<>();
                for (int i = 0; i < hits.size() && i < 6; i++) if (hits.get(i).score >= f.score - 0.005) f.several.add(people.get(hits.get(i).index));
            }
        }
        learned(heard, people, f);
        return f;
    }

    /** The same person saved twice isn't a real choice. The list is already in order of preference. */
    private static List<Names.Hit> distinct(List<Names.Hit> hits, List<Person> people) {
        List<Names.Hit> out = new ArrayList<>();
        for (Names.Hit h : hits) {
            boolean seen = false;
            for (Names.Hit d : out) seen |= people.get(d.index).plain.equals(people.get(h.index).plain);
            if (!seen) out.add(h);
        }
        return out;
    }

    static boolean same(String a, String b) {
        String x = a.replaceAll("\\D", ""), y = b.replaceAll("\\D", "");
        int n = Math.min(10, Math.min(x.length(), y.length()));
        return n >= 6 ? x.endsWith(y.substring(y.length() - n)) || y.endsWith(x.substring(x.length() - n)) : x.equals(y);
    }

    // ------------------------------------------------------------------ names learned from the person's own answers

    private static final String LEARNED = "learned_names", USED = "named_people", GROUP = "@group";

    private static SharedPreferences store() {
        return app.getSharedPreferences(TestRun.active(app) ? LEARNED + "_test" : LEARNED, Context.MODE_PRIVATE);
    }

    /** Learned names were replaced by a backup. */
    static void forgetRecent() { synchronized (Contacts.class) { recent.clear(); } }

    static void forgetTests(Context c) { c.getSharedPreferences(LEARNED + "_test", Context.MODE_PRIVATE).edit().clear().apply(); }

    /** What was learned: heard words to the contact's name, or "@group". For the screen that lists them. */
    static Map<String, String> lessons(Context c) {
        Map<String, String> out = new java.util.TreeMap<>();
        for (Map.Entry<String, ?> e : c.getSharedPreferences(LEARNED, Context.MODE_PRIVATE).getAll().entrySet())
            out.put(e.getKey(), String.valueOf(e.getValue()).replaceFirst("^\\d+\t", ""));
        return out;
    }

    static void unlearn(Context c, String heard) {
        c.getSharedPreferences(LEARNED, Context.MODE_PRIVATE).edit().remove(heard).apply();
        synchronized (Contacts.class) { recent.clear(); }
    }

    private static void learned(List<String> heard, List<Person> people, Found f) {
        if (app == null) return;
        SharedPreferences p = store();
        for (String h : heard) {
            String v = p.getString(Names.tidy(h), null);
            if (v == null) continue;
            String[] c = v.split("\t", 2);
            int times = Integer.parseInt(c[0]);
            if (c[1].equals(GROUP)) { if (f.score < 0.93) { f.person = null; f.group = f.learned = true; } return; }
            Person who = null;
            for (Person x : people) if (x.name.equals(c[1])) { who = x; break; }
            if (who == null) continue;                          // no longer in the contacts
            // Words that are exactly someone's name belong to that person. For two people with that name, a choice made twice sticks.
            boolean exact = f.score >= 0.93, among = f.several.contains(who);
            if (exact && !among) return;
            f.options.remove(who);
            f.options.add(0, who);
            if (exact && times < 2) { f.several.remove(who); f.several.add(0, who); return; }
            f.person = who;
            f.several = Collections.emptyList();
            f.score = Math.max(f.score, 0.96);
            f.learned = true;
            return;
        }
    }

    /** The person said yes to who for these words. person null means it's a WhatsApp group. */
    static void learn(String heard, Person who) {
        String h = Names.tidy(heard), spelt = Names.spelled(h);
        if (app == null || h.length() < 3 || h.length() > 40 || spelt != null) return;
        Found f = find(h);
        if (who != null && f.person == who && f.score >= 0.9 && !f.learned) return;        // needs no help
        if (f.score >= 0.93 && !f.learned && (who == null || !f.several.contains(who))) return;   // exactly someone else's name
        String name = who == null ? GROUP : who.name, old = store().getString(h, "");
        int times = old.endsWith("\t" + name) ? Integer.parseInt(old.split("\t")[0]) + 1 : 1;
        store().edit().putString(h, times + "\t" + name).apply();
        synchronized (Contacts.class) { recent.clear(); }
        Log.i(TalkService.TAG, "learned '" + Private.of(h) + "' -> '" + Private.of(name) + "' x" + times);
    }

    /** The person said no to who for these words. */
    static void unlearn(String heard, Person who) {
        String h = Names.tidy(heard);
        if (app == null || who == null || !store().getString(h, "").endsWith("\t" + who.name)) return;
        store().edit().remove(h).apply();
        synchronized (Contacts.class) { recent.clear(); }
        Log.i(TalkService.TAG, "forgot '" + Private.of(h) + "' -> '" + Private.of(who.name) + "'");
    }

    /** People you often name are preferred when it's close. */
    static void used(Person p) {
        if (app == null || TestRun.active(app)) return;
        p.used++;
        p.entry.lift = Math.min(0.04, (p.starred ? 0.02 : 0) + 0.01 * p.used);
        app.getSharedPreferences(USED, Context.MODE_PRIVATE).edit().putInt(p.plain, p.used).apply();
        synchronized (Contacts.class) { recent.clear(); }
    }

    /** Contacts whose saved name contains these letters, for choosing one on screen. */
    static List<Person> search(String letters, int max) {
        String q = Fuzzy.normalize(letters);
        List<Person> out = new ArrayList<>();
        for (Person p : all) if (out.size() < max && (p.plain.startsWith(q) || p.plain.contains(" " + q))) out.add(p);
        return out;
    }

    /**
     * A rough "how it sounds" spelling, tuned for Indian names in English letters: Lakshmi and
     * Laxmi, Kavya and Kaviya, Vijay and Wijay, Pooja and Puja come out the same.
     */
    static String sound(String s) {
        String t = Fuzzy.normalize(s).replaceAll("[^a-z]", "");
        t = t.replace("x", "ks").replace("ck", "k").replace("sch", "s").replace("ch", "C").replace("sh", "s")
                .replace("ph", "f").replace("th", "t").replace("dh", "d").replace("bh", "b").replace("kh", "k")
                .replace("gh", "g").replace("jh", "j").replace("wh", "v")
                .replace("ee", "i").replace("ea", "i").replace("oo", "u").replace("ou", "u").replace("au", "o").replace("aw", "o")
                .replace("iy", "i").replace("y", "i").replace("w", "v").replace("q", "k").replace("c", "k").replace("z", "s")
                .replace("C", "c").replace("h", "");
        return t.replaceAll("(.)\\1+", "$1");
    }

    /** Turns names saved in Hindi, Tamil and other scripts into English letters. */
    static String latin(String s) {
        if (Build.VERSION.SDK_INT < 29) return s;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i)) && s.charAt(i) > 0x024F) {
                try { return android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII").transliterate(s); }
                catch (RuntimeException e) { return s; }
            }
        }
        return s;
    }
}
