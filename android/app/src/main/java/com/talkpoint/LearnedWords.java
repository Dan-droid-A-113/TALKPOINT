package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * [feature: learned words] Keeps on this phone what WordLearner has learned, next to the learned names. During a test run it's
 * another shelf, so a test neither uses nor changes the person's own.
 */
final class LearnedWords implements WordLearner.Shelf {

    static final String STORE = "learned_words";

    private final Context c;

    LearnedWords(Context c) { this.c = c; }

    private static SharedPreferences store(Context c) { return c.getSharedPreferences(TestRun.active(c) ? STORE + "_test" : STORE, Context.MODE_PRIVATE); }

    @Override public Map<String, String> all() {
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, ?> e : store(c).getAll().entrySet()) out.put(e.getKey(), String.valueOf(e.getValue()));
        return out;
    }

    @Override public void put(String key, String value) { store(c).edit().putString(key, value).apply(); }

    @Override public void remove(String key) { store(c).edit().remove(key).apply(); }

    /** For the screen that lists them, in the order of the alphabet. What isn't used yet, or was turned down, is left out. */
    static List<WordLearner.Word> list(Context c) {
        List<WordLearner.Word> all = WordLearner.read(new LearnedWords(c).all());
        all.removeIf(w -> w.trust < 1);
        all.sort((a, b) -> a.heard.compareTo(b.heard));
        return all;
    }

    static void clear(Context c) { store(c).edit().clear().apply(); }

    static void forgetTests(Context c) { c.getSharedPreferences(STORE + "_test", Context.MODE_PRIVATE).edit().clear().apply(); }
}
