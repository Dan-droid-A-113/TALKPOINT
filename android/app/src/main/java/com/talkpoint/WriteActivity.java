package com.talkpoint;

import android.Manifest;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Map;

/** A box to practise writing in, plus saved details, learned fixes and tongue clicks. */
public class WriteActivity extends Activity {

    private static final int INK = 0xFF111111, GRAPHITE = 0xFF5A5A5A, PAPER = 0xFFFFFFFF, MIST = 0xFFF1F1F1;
    private float dp;
    private LinearLayout page;
    private EditText practice;
    private String kept = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        Page.darkIcons(this);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        build();
    }

    @Override protected void onPause() { stopTrying(); super.onPause(); }

    private void build() {
        if (practice != null) kept = practice.getText().toString();
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        scroll.setFitsSystemWindows(true);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(px(24), px(28), px(24), px(48));
        scroll.addView(page);

        add(text("Writing", 28, INK, true), 0);
        add(text("Practise here", 16, GRAPHITE, true), 20);
        practice = new EditText(this);
        practice.setText(kept);
        practice.setSelection(kept.length());
        practice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        practice.setTextColor(INK);
        practice.setMinLines(3);
        practice.setGravity(Gravity.TOP);
        practice.setContentDescription("Practice box");
        practice.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        add(practice, 4);
        practice.requestFocus();
        if (TestRun.active(this)) {                 // a password box for the silent test
            EditText secret = new EditText(this);
            secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            secret.setContentDescription("Test password box");
            add(secret, 4);
        }
        add(text("Say “Talkpoint”, then:\n"
                + "“type see you tomorrow”\n"
                + "“delete the last word”, “backspace 5 times”, “delete that”\n"
                + "“replace tomorrow with today”, “I meant Lakshmi”\n"
                + "“new line”, “select all”, “copy that”, “paste”\n"
                + "“go to the start of the text”, “go after meeting”\n"
                + "“show words”, then “delete 4”\n"
                + "“undo”, “redo”, “clear text”\n"
                + "“type…” and go on talking, whole paragraphs. One tongue click ends it", 16, GRAPHITE, false), 12);

        add(text("My details", 22, INK, true), 32);
        add(text("For “type my roll number”. Kept on this phone only. Don't put passwords or card numbers here.", 15, GRAPHITE, false), 4);
        for (Map.Entry<String, String> d : Writer.details(this).entrySet())
            row(d.getKey(), d.getValue(), "Remove", v -> { Writer.setDetail(this, d.getKey(), null); build(); });
        final EditText name = field("Name, such as roll number"), value = field("What to type");
        add(button("Save", v -> {
            String key = Keys.key(name.getText().toString()), val = value.getText().toString().trim();
            if (key.isEmpty() || val.isEmpty()) { note("Fill in both boxes first"); return; }
            if (Keys.secret(key)) { note("Passwords, PINs, and card and ID numbers aren't kept here"); return; }
            Writer.setDetail(this, key, val);
            build();
        }), 12);

        add(text("Learned fixes", 22, INK, true), 32);
        Map<String, String> fixes = Writer.fixes(this);
        add(text(fixes.isEmpty() ? "None yet. When you correct the same misheard word three times, Talkpoint offers to do it for you."
                : "These are changed for you as you type by voice.", 15, GRAPHITE, false), 4);
        for (Map.Entry<String, String> f : fixes.entrySet())
            row(f.getKey(), f.getValue(), "Remove", v -> { Writer.removeFix(this, f.getKey()); build(); });

        add(text("Tongue clicks", 22, INK, true), 32);
        final SharedPreferences p = getSharedPreferences(TalkService.PREFS, MODE_PRIVATE);
        // [feature: keep typing]
        add(toggle("One click ends typing", Features.on(this, Features.KEEP), c -> Features.set(this, Features.KEEP, c)), 8);
        add(text("After “type…” everything you say is written down. One click with your tongue, a “tsk” or a “tock” with a short silence around it, and Talkpoint takes commands again.", 15, GRAPHITE, false), 4);
        add(toggle("Two quick clicks clear the text box", Writer.clicksOn(this), c -> p.edit().putBoolean(Writer.PREF_CLICKS, c).apply()), 12);
        add(text("“Undo” brings the text back.", 15, GRAPHITE, false), 4);
        String mine = p.getString(Writer.PREF_MY_CLICK, "");
        add(text(mine.isEmpty() ? "Any tongue click counts, and now and then a pen, a mouse or a water drop. Teach it yours, and only yours does." : "Talkpoint knows your click, so only yours counts.", 15, GRAPHITE, false), 16);
        tryState = text("", 18, INK, true);
        add(teachBtn = button(mine.isEmpty() ? "Teach it my click" : "Teach it again", v -> { if (tap == null) startTrying(true); else stopTrying(); }), 12);
        if (!mine.isEmpty()) add(button("Forget my click", v -> { p.edit().remove(Writer.PREF_MY_CLICK).apply(); TalkService.clicksChanged(); build(); }), 8);
        add(tryBtn = button("Try it", v -> { if (tap == null) startTrying(false); else stopTrying(); }), 8);
        add(tryState, 12);
        setContentView(scroll);
    }

    // ------------------------------------------------------------------ trying the clicks

    private final Handler main = new Handler(Looper.getMainLooper());
    private VoiceTap tap;
    private ClickFinder finder;
    private TextView tryState;
    private View tryBtn, teachBtn;
    private int ones, doubles;
    private java.util.List<ClickFinder.Click> lessons;       // while it's being taught

    private void startTrying(boolean teach) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { tryState.setText("Allow the microphone in Talkpoint first"); return; }
        TalkService.setEnrolling(true);
        ones = doubles = 0;
        lessons = teach ? new java.util.ArrayList<>() : null;
        String mine = getSharedPreferences(TalkService.PREFS, MODE_PRIVATE).getString(Writer.PREF_MY_CLICK, "");
        finder = new ClickFinder(teach ? 1 : 0, !teach, true, teach ? null : ClickFinder.Click.from(mine));
        tap = new VoiceTap();
        tap.onClicks = () -> main.post(() -> doubles++);
        tap.onClick = c -> main.post(() -> heard(c));
        tap.clicks = finder;
        main.postDelayed(() -> { if (tap != null && !tap.start()) { tryState.setText("The microphone is busy. Try again"); stopTrying(); } }, 900);
        ((TextView) (teach ? teachBtn : tryBtn)).setText("Stop");
        tryState.setText(teach ? "Click your tongue " + Dictation.LESSONS + " times, one second apart" : "Listening. Click your tongue");
        if (!teach) main.postDelayed(show, 1200);
        main.postDelayed(giveUp, 60_000);
    }

    private void heard(ClickFinder.Click c) {
        ones++;
        if (lessons == null || c == null || tap == null) return;
        lessons.add(c);
        if (lessons.size() < Dictation.LESSONS) { tryState.setText(lessons.size() + " of " + Dictation.LESSONS); return; }
        getSharedPreferences(TalkService.PREFS, MODE_PRIVATE).edit().putString(Writer.PREF_MY_CLICK, ClickFinder.Click.of(lessons).toString()).apply();
        stopTrying();
        TalkService.clicksChanged();
        build();
        tryState.setText("Learned your click");
    }

    private final Runnable giveUp = this::stopTrying;
    private final Runnable show = new Runnable() {
        @Override public void run() {
            if (tap == null || finder == null) return;
            if (finder.singles > 0 || !finder.why.isEmpty()) tryState.setText("One click: " + ones + "\nTwo quick clicks: " + doubles + (finder.why.isEmpty() ? "" : "\nThe last sound didn't count: " + finder.why));
            main.postDelayed(this, 200);
        }
    };

    private void stopTrying() {
        if (tap == null) return;
        tap.stop();
        tap = null;
        main.removeCallbacks(show);
        main.removeCallbacks(giveUp);
        TalkService.setEnrolling(false);
        if (tryBtn != null) ((TextView) tryBtn).setText("Try it");
        if (teachBtn != null) ((TextView) teachBtn).setText("Teach it my click");
    }

    private Switch toggle(String label, boolean on, java.util.function.Consumer<Boolean> then) {
        Switch w = new Switch(this);
        w.setText(label);
        w.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        w.setTextColor(INK);
        w.setTypeface(Letters.page(this, 17, false));
        w.setChecked(on);
        w.setOnCheckedChangeListener((x, c) -> then.accept(c));
        return w;
    }

    // ------------------------------------------------------------------ pieces

    private int px(float v) { return Math.round(v * dp); }

    private void add(View v, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(top);
        page.addView(v, lp);
    }

    private void note(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show(); }

    private EditText field(String label) {
        add(text(label, 15, GRAPHITE, true), 12);
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        e.setTextColor(INK);
        e.setContentDescription(label);
        add(e, 0);
        return e;
    }

    private void row(String left, String right, String action, View.OnClickListener go) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(left, 15, GRAPHITE, false));
        col.addView(text(right, 17, INK, true));
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView b = text(action, 15, INK, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(px(48));
        b.setPadding(px(16), 0, 0, 0);
        b.setContentDescription(action + " " + left);
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(go);
        r.addView(b);
        add(r, 12);
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Letters.page(this, sp, bold));
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    private View button(String s, View.OnClickListener go) {
        TextView t = text(s, 17, INK, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(px(48));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(24));
        bg.setColor(MIST);
        t.setBackground(bg);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(go);
        return t;
    }
}
