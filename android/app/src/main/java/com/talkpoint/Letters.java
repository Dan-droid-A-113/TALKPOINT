package com.talkpoint;

import android.content.Context;
import android.graphics.Typeface;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

/**
 * The letters Talkpoint writes with: Geist, and Doto for large words out of dots (both SIL Open Font License 1.1, see docs/licences.md), since
 * 27 December. He may want the ones from before back: Google Sans or Plus Jakarta Sans. Another font with a weight axis can simply take the place of
 * assets/letters.ttf, and another one out of dots that of assets/dots.ttf. The files are cut down to Latin letters. A sign they don't have, of
 * Tamil or Hindi for example, comes from the phone's own fonts.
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

    private static Typeface dots;
    /** Large words out of dots, in capitals. */
    static synchronized Typeface dots(Context c) {
        if (dots == null) try { dots = Typeface.createFromAsset(c.getAssets(), "dots.ttf"); } catch (RuntimeException e) { Log.w(TalkService.TAG, "dots: " + e); dots = of(c, 600); }
        return dots;
    }

    /** For a line of text on one of Talkpoint's own pages. */
    static Typeface page(Context c, float sp, boolean bold) { return of(c, bold ? 560 : 400); }
}
