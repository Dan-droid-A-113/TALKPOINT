package com.talkpoint;

import android.content.Context;
import android.graphics.Typeface;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

/**
 * The letters Talkpoint writes with: Google Sans (SIL Open Font License 1.1, see docs/licences.md), his choice of 25 December. The file
 * is cut down to Latin letters and has every weight in it. A sign it doesn't have, of Tamil or Hindi for example, comes from the
 * phone's own fonts. Another font with a weight axis can simply take its place in assets/letters.ttf.
 */
final class Letters {

    private static final Map<Integer, Typeface> MADE = new HashMap<>();

    private Letters() {}

    /** weight: 400 plain to 700 bold. */
    static synchronized Typeface of(Context c, int weight) {
        Typeface t = MADE.get(weight);
        if (t != null) return t;
        try { t = new Typeface.Builder(c.getAssets(), "letters.ttf").setFontVariationSettings("'wght' " + weight).setWeight(weight).build(); }
        catch (RuntimeException e) { Log.w(TalkService.TAG, "letters: " + e); }
        if (t == null) t = Typeface.create(weight >= 550 ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL);
        MADE.put(weight, t);
        return t;
    }

    /** For a line of text on one of Talkpoint's own pages. */
    static Typeface page(Context c, float sp, boolean bold) { return of(c, bold ? 600 : 400); }
}
