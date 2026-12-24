package com.talkpoint;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.LinkedHashMap;
import java.util.Map;

/** One scrolling page in Talkpoint's plain black and white, and the pieces it's made of. */
abstract class Page extends Activity {

    static final int INK = 0xFF111111, GRAPHITE = 0xFF5A5A5A, PAPER = 0xFFFFFFFF, MIST = 0xFFF1F1F1, RULE = 0xFFE3E3E3;

    private float dp;
    private LinearLayout page;
    ScrollView scroll;
    final Map<String, View> places = new LinkedHashMap<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        darkIcons(this);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        build();
    }

    abstract void fill();

    /** The clock and battery at the top in black. On a white page the usual white ones can't be seen. */
    static void darkIcons(Activity a) {
        a.getWindow().setStatusBarColor(PAPER);
        a.getWindow().setNavigationBarColor(PAPER);
        a.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    /** Makes the page again and stays where it was scrolled to. */
    final void build() {
        final int at = scroll == null ? 0 : scroll.getScrollY();
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        scroll.setFitsSystemWindows(true);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(px(24), px(28), px(24), px(48));
        scroll.addView(page);
        places.clear();
        fill();
        setContentView(scroll);
        if (at > 0) scroll.post(() -> scroll.scrollTo(0, at));
    }

    int px(float v) { return Math.round(v * dp); }
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    void add(View v, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(top);
        page.addView(v, lp);
    }

    void heading(String s, String place) {
        View line = new View(this);
        line.setBackgroundColor(RULE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1));
        lp.topMargin = px(28);
        page.addView(line, lp);
        add(text(s, 22, INK, true), 20);
        places.put(place, line);
    }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    Switch toggle(String name, boolean on, java.util.function.Consumer<Boolean> go) {
        Switch s = new Switch(this);
        s.setText(name);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        s.setTextColor(INK);
        s.setMinHeight(px(48));
        s.setChecked(on);
        s.setOnCheckedChangeListener((b, c) -> go.accept(c));
        return s;
    }

    void tap(View v, View.OnClickListener go) { v.setClickable(true); v.setFocusable(true); v.setOnClickListener(go); }

    TextView button(String s, boolean strong, View.OnClickListener go) {
        TextView t = text(s, 16, strong ? PAPER : INK, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(px(48));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(24));
        bg.setColor(strong ? INK : MIST);
        t.setBackground(bg);
        tap(t, go);
        return t;
    }

    /** Words on the left, something to press on the right. */
    LinearLayout row(String title, String under, String action, View.OnClickListener go) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(title, 17, INK, true));
        if (!under.isEmpty()) col.addView(text(under, 14, GRAPHITE, false));
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!action.isEmpty()) {
            TextView b = text(action, 15, INK, true);
            b.setGravity(Gravity.CENTER);
            b.setMinHeight(px(48));
            b.setMinWidth(px(64));
            b.setPadding(px(16), 0, 0, 0);
            b.setContentDescription(action + " " + title);
            tap(b, go);
            r.addView(b);
        }
        return r;
    }
}
