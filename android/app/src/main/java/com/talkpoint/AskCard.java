package com.talkpoint;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The small panel that asks before something goes to the wrong person: "Call Gokul?", with the
 * number under it. Everything on it can be said or tapped. It never takes the keyboard.
 */
final class AskCard extends LinearLayout {

    /** One thing that can be picked. */
    static final class Choice {
        final String label, detail;
        final Names.Entry entry;            // to recognise the name when it's said; null for "Search WhatsApp"
        final Contacts.Person person;       // who it is, null when it isn't a person
        final Runnable go;
        Choice(String label, String detail, Contacts.Person person, Runnable go) {
            this.label = label;
            this.detail = detail == null ? "" : detail;
            this.person = person;
            this.entry = new Names.Entry(person != null ? person.plain : Fuzzy.normalize(label));
            this.go = go;
        }
    }

    private final float dp;
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long from, until;

    /**
     * yes is the wording of the main button ("Call"), or empty when a number has to be picked.
     * The first choice is what "yes" stands for; the rest are listed with their numbers.
     */
    AskCard(Context c, String title, String detail, String yes, String no, List<Choice> choices, long until,
            java.util.function.Consumer<Choice> pick, Runnable refuse) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        this.from = SystemClock.uptimeMillis();
        this.until = until;
        setOrientation(VERTICAL);
        setPadding(px(20), px(18), px(20), px(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2000000);
        bg.setCornerRadius(px(20));
        bg.setStroke(px(1), 0x33FFFFFF);
        setBackground(bg);
        setWillNotDraw(false);
        bar.setColor(0xE6FFFFFF);

        TextView t = text(title, 22, 0xFFFFFFFF, true);
        t.setMaxLines(2);
        addView(t);
        if (!detail.isEmpty()) { TextView d = text(detail, 15, 0xB3FFFFFF, false); d.setMaxLines(detail.length() > 160 ? 14 : 3); add(d, 2); }

        boolean main = !yes.isEmpty() && !choices.isEmpty();
        List<Choice> rows = main ? choices.subList(1, choices.size()) : choices;
        for (int i = 0; i < rows.size(); i++) {
            final Choice r = rows.get(i);
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(px(48));
            TextView n = text(String.valueOf(i + (main ? 2 : 1)), 15, 0xB3FFFFFF, true);
            n.setMinWidth(px(28));
            row.addView(n);
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(VERTICAL);
            TextView l = text(r.label, 17, 0xFFFFFFFF, false);
            l.setMaxLines(2);
            col.addView(l);
            if (!r.detail.isEmpty()) col.addView(text(r.detail, 14, 0xB3FFFFFF, false));
            row.addView(col, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.setContentDescription(r.label);
            row.setClickable(true);
            row.setOnClickListener(v -> pick.accept(r));
            add(row, i == 0 ? 10 : 0);
        }

        LinearLayout buttons = new LinearLayout(c);
        if (main) buttons.addView(button(yes, true, v -> pick.accept(choices.get(0))), new LayoutParams(0, px(52), 1));
        LayoutParams lp = new LayoutParams(0, px(52), 1);
        if (main) lp.leftMargin = px(10);
        buttons.addView(button(no, false, v -> refuse.run()), lp);
        add(buttons, 14);
    }

    /** More time, because the person is still talking about it. */
    void extend(long until) { from = SystemClock.uptimeMillis(); this.until = until; invalidate(); }

    /** top: the first line below the island, or the pill. */
    WindowManager.LayoutParams window(int screenWidth, int top) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(Math.min(screenWidth - px(24), px(420)), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = top;
        return lp;
    }

    /** The time left, as a line along the bottom that gets shorter. */
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float left = (until - SystemClock.uptimeMillis()) / (float) Math.max(1, until - from);
        if (left <= 0) return;
        float w = (getWidth() - 2 * px(20)) * Math.min(1, left), y = getHeight() - px(7);
        c.drawRoundRect(px(20), y, px(20) + w, y + 2 * dp, dp, dp, bar);
        postInvalidateDelayed(50);
    }

    static List<Names.Entry> entries(List<Choice> choices) {
        List<Names.Entry> out = new ArrayList<>();
        for (Choice c : choices) out.add(c.entry);
        return out;
    }

    private int px(float v) { return Math.round(v * dp); }

    private void add(View v, int top) {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(top);
        addView(v, lp);
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private View button(String s, boolean strong, View.OnClickListener go) {
        TextView t = text(s, 17, strong ? 0xFF000000 : 0xFFFFFFFF, true);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(1);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(26));
        bg.setColor(strong ? 0xFFFFFFFF : 0x26FFFFFF);
        t.setBackground(bg);
        t.setClickable(true);
        t.setOnClickListener(go);
        return t;
    }
}
