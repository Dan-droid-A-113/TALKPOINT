package com.talkpoint;

import android.Manifest;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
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

/** A box to practise writing in, plus saved details, learned fixes and the tongue-click switch. */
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
                + "“start typing”, then just talk, then “stop typing”", 16, GRAPHITE, false), 12);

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

        add(text("Two tongue clicks", 22, INK, true), 32);
        final SharedPreferences p = getSharedPreferences(TalkService.PREFS, MODE_PRIVATE);
        Switch on = new Switch(this);
        on.setText("Clear the text box");
        on.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        on.setTextColor(INK);
        on.setChecked(Writer.clicksOn(this));
        on.setOnCheckedChangeListener((x, c) -> p.edit().putBoolean(Writer.PREF_CLICKS, c).apply());
        add(on, 8);
        add(text("Two quick “tock” sounds select everything in the box you're in and delete it. “Undo” brings it back. "
                + "Try it first: water drops, taps and other sharp knocks can sound the same, and the voice lock can't tell whose click it was.", 15, GRAPHITE, false), 4);
        tryState = text("", 18, INK, true);
        add(tryBtn = button("Try it", v -> { if (tap == null) startTrying(); else stopTrying(); }), 12);
        add(tryState, 12);
        setContentView(scroll);
    }

    // ------------------------------------------------------------------ trying the clicks

    private final Handler main = new Handler(Looper.getMainLooper());
    private VoiceTap tap;
    private ClickFinder finder;
    private TextView tryState;
    private View tryBtn;
    private int doubles;

    private void startTrying() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { tryState.setText("Allow the microphone in Talkpoint first"); return; }
        TalkService.setEnrolling(true);
        doubles = 0;
        finder = new ClickFinder(0);
        tap = new VoiceTap();
        tap.onClicks = () -> main.post(() -> doubles++);
        tap.clicks = finder;
        main.postDelayed(() -> { if (tap != null && !tap.start()) { tryState.setText("The microphone is busy. Try again"); stopTrying(); } }, 900);
        ((TextView) tryBtn).setText("Stop");
        tryState.setText("Listening. Click your tongue twice, then stay quiet for a second");
        main.postDelayed(show, 1200);
        main.postDelayed(giveUp, 60_000);
    }

    private final Runnable giveUp = this::stopTrying;
    private final Runnable show = new Runnable() {
        @Override public void run() {
            if (tap == null || finder == null) return;
            if (finder.singles > 0) tryState.setText("Double clicks: " + doubles + "\nSingle clicks heard: " + finder.singles
                    + (doubles == 0 && !finder.why.isEmpty() ? "\nThe last pair didn't count: " + finder.why : ""));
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
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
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
