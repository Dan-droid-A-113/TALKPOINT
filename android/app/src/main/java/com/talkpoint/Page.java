package com.talkpoint;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One scrolling page of Talkpoint's own: a title out of dots, and white sheets on grey with what belongs together on each. All pages are made of
 * these pieces, so they look alike. The colours and the drawn things are in Look. [feature: controls page]
 */
abstract class Page extends Activity {

    /** PAPER is what's written with on black. */
    static final int INK = Look.INK, GRAPHITE = Look.SOFT, PAPER = Look.LIGHT, MIST = Look.MIST;
    static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT, MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    static final int SIDE = 16, GAP = 12;                 // beside the page, and between two tiles

    float dp;
    ScrollView scroll;
    LinearLayout page;
    private LinearLayout sheet;                           // the one that's being filled
    final Map<String, View> places = new LinkedHashMap<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setStatusBarColor(Look.PAPER);
        getWindow().setNavigationBarColor(Look.PAPER);
        // The clock and battery at the top in black. On a light page the usual white ones can't be seen.
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        build();
    }

    abstract void fill();

    /** Makes the page again and stays where it was scrolled to. */
    void build() {
        final int at = scroll == null ? 0 : scroll.getScrollY();
        blank();
        fill();
        setContentView(scroll);
        if (at > 0) scroll.post(() -> scroll.scrollTo(0, at));
    }

    /** An empty page. */
    final void blank() {
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Look.PAPER);
        scroll.setFitsSystemWindows(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOnApplyWindowInsetsListener((v, i) -> { WindowInsets left = v.onApplyWindowInsets(i); v.postDelayed(this::inSight, 120); return left; });
        page = box(true);
        page.setPadding(px(SIDE), px(18), px(SIDE), px(48));
        scroll.addView(page);
        sheet = null;
        places.clear();
    }

    /** What's written in stays above the keyboard. Since Android 15 a page isn't made smaller for it any more, it only gets a margin at the bottom, and then nothing scrolls by itself. */
    private void inSight() {
        View f = scroll.findFocus();
        if (!(f instanceof EditText)) return;
        Rect r = new Rect(0, 0, f.getWidth(), f.getHeight());
        scroll.offsetDescendantRectToMyCoords(f, r);
        int top = scroll.getScrollY(), over = r.bottom + px(76) - top - (scroll.getHeight() - scroll.getPaddingBottom());        // and the button below it
        over = Math.min(over, r.top - px(12) - top - scroll.getPaddingTop());
        if (over > 0) scroll.smoothScrollBy(0, over);
    }

    // ------------------------------------------------------------------ pieces

    final int px(float v) { return Math.round(v * dp); }
    final void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    final LinearLayout box(boolean upright) { LinearLayout l = new LinearLayout(this); l.setOrientation(upright ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL); return l; }
    static LinearLayout.LayoutParams lp(int w, int h, float weight) { return new LinearLayout.LayoutParams(w, h, weight); }
    final void put(LinearLayout in, View v, int top) { LinearLayout.LayoutParams p = lp(MATCH, WRAP, 0); p.topMargin = px(top); in.addView(v, p); }

    /** What belongs together lies on one sheet. */
    final LinearLayout sheet() {
        LinearLayout l = box(true);
        l.setBackground(new Look.Sheet(this, Look.ROUND, Look.TILE));
        l.setPadding(px(22), px(20), px(22), px(22));
        put(page, l, page.getChildCount() == 0 ? 0 : GAP);
        return sheet = l;
    }

    /** On the sheet that's being filled, so many dp below what's there already. */
    final void add(View v, int top) { if (sheet == null) sheet(); put(sheet, v, sheet.getChildCount() == 0 ? 0 : top); }

    /** The name of the page, out of dots, and the way back. */
    final void title(String s) { title(s, true); }
    final void title(String s, boolean back) {
        LinearLayout l = box(false);
        l.setGravity(Gravity.CENTER_VERTICAL);
        if (back) {
            LinearLayout b = box(false);
            b.setGravity(Gravity.CENTER);
            b.setBackground(new Look.Sheet(this, 24, Look.TILE));
            b.addView(new Look.Icon(this, Look.BACK, 24, INK));
            b.setContentDescription("Back");
            tap(b, v -> onBackPressed());
            l.addView(b, lp(px(48), px(48), 0));
        }
        LinearLayout.LayoutParams p = lp(0, WRAP, 1);
        p.leftMargin = px(back ? 14 : 4);
        l.addView(name(s, back ? 26 : 34), p);
        l.setMinimumHeight(px(48));
        page.addView(l, lp(MATCH, WRAP, 0));
    }

    /** Begins a new sheet. */
    final void heading(String s, String place) {
        places.put(place, sheet());
        add(text(s, 20, INK, true), 0);
    }

    final TextView text(String s, float sp, int color, boolean bold) {
        // Where nothing is said yet there's no gap either.
        TextView t = new TextView(this) { @Override public void setText(CharSequence x, BufferType k) { super.setText(x, k); setVisibility(x == null || x.length() == 0 ? GONE : VISIBLE); } };
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Letters.page(this, sp, bold));
        t.setLineSpacing(0, sp > 24 ? 1.1f : s.length() > 60 ? 1.32f : 1.2f);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** Large words out of dots. They're only made for capitals, so that's how they're written, and only on what's large. */
    final TextView dots(String s, float sp, int color) {
        TextView t = text(s.toUpperCase(Locale.ROOT), sp, color, false);
        t.setTypeface(Letters.dots(this));
        t.setLetterSpacing(-0.03f);
        return t;
    }

    /** The name of a page is large already, so it doesn't grow with the letters of the phone. */
    final TextView name(String s, float size) { TextView t = dots(s, size, INK); t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size); return t; }

    final float big() { return getResources().getConfiguration().fontScale; }
    /** On tiles the letters grow with those of the phone only so far. The pages behind them have them in full size. */
    final float cap(float sp) { return big() > 1.3f ? sp * 1.3f / big() : sp; }

    final Switch toggle(String name, boolean on, java.util.function.Consumer<Boolean> go) {
        Switch s = new Switch(this);
        s.setText(name);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        s.setTextColor(INK);
        s.setTypeface(Letters.page(this, 17, true));
        s.setMinHeight(px(48));
        s.setSwitchPadding(px(14));
        s.setSwitchMinWidth(px(54));
        s.setTrackDrawable(new Look.Part(this, false));
        s.setThumbDrawable(new Look.Part(this, true));
        s.setBackground(null);
        s.setChecked(on);
        s.setOnCheckedChangeListener((b, c) -> go.accept(c));
        return s;
    }

    final void tap(View v, View.OnClickListener go) { v.setClickable(true); v.setFocusable(true); v.setOnClickListener(go); }

    final TextView button(String s, boolean strong, View.OnClickListener go) {
        TextView t = text(s, 16, strong ? PAPER : INK, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(px(50));
        t.setPadding(px(20), px(6), px(20), px(6));
        t.setBackground(new Look.Sheet(this, 25, strong ? INK : MIST));
        tap(t, go);
        return t;
    }

    /** Something to write in. */
    final <T extends EditText> T field(T e, float sp) {
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        e.setTextColor(INK);
        e.setHintTextColor(0xFF6E6E6E);
        e.setTypeface(Letters.page(this, sp, false));
        e.setMinHeight(px(52));
        e.setBackground(new Look.Sheet(this, 20, MIST));
        e.setPadding(px(18), px(12), px(18), px(12));
        e.setOnFocusChangeListener((v, on) -> { if (on) v.postDelayed(this::inSight, 250); });
        return e;
    }

    /** Words on the left, something to press on the right. What's chosen is black, as everything is that's on. */
    final LinearLayout row(String title, String under, String action, View.OnClickListener go) {
        LinearLayout r = box(false), col = box(true);
        r.setGravity(Gravity.CENTER_VERTICAL);
        col.addView(text(title, 17, INK, true));
        if (!under.isEmpty()) put(col, text(under, 14, GRAPHITE, false), 3);
        r.addView(col, lp(0, WRAP, 1));
        if (!action.isEmpty()) {
            boolean chosen = action.matches("In use|Chosen");
            TextView b = text(action, 15, chosen ? PAPER : INK, true);
            b.setGravity(Gravity.CENTER);
            b.setMinHeight(px(48));
            b.setMinWidth(px(64));
            b.setPadding(px(18), 0, px(18), 0);
            b.setBackground(new Look.Sheet(this, 24, chosen ? INK : MIST));
            b.setContentDescription(action + " " + title);
            tap(b, go);
            LinearLayout.LayoutParams p = lp(WRAP, WRAP, 0);
            p.leftMargin = px(12);
            r.addView(b, p);
        }
        return r;
    }
}
