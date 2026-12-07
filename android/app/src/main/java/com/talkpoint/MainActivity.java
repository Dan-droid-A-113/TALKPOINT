package com.talkpoint;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * The setup screen. Someone with use of their hands (a carer, family member or therapist)
 * goes through it once; after that the phone is used by voice alone.
 */
public class MainActivity extends Activity {

    private static final int INK = 0xFF000000;
    private static final int PAPER = 0xFFFFFFFF;
    private static final int GRAPHITE = 0xFF4D4D4D;
    private static final int RULE = 0xFFE3E3E3;
    private static final int MIST = 0xFFF2F2F2;

    private LinearLayout page;
    private float dp;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    @Override protected void onResume() {
        super.onResume();
        build();   // permissions may have changed while the user was in Settings
    }

    private void build() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        scroll.setFitsSystemWindows(true);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = px(24);
        page.setPadding(pad, px(28), pad, px(48));
        scroll.addView(page);

        boolean mic = granted(Manifest.permission.RECORD_AUDIO);
        boolean calls = granted(Manifest.permission.ANSWER_PHONE_CALLS);
        boolean on = serviceOn();

        // Hero: the state of the thing, said plainly, with the same ring the overlay uses.
        LinearLayout hero = row();
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.addView(new Ring(on && mic), new LinearLayout.LayoutParams(px(56), px(56)));
        TextView state = text(on && mic ? "Listening" : on ? "Needs the microphone" : "Off", 32, INK, true);
        state.setPadding(px(16), 0, 0, 0);
        hero.addView(state);
        page.addView(hero);

        add(text(on && mic
                ? "Say “help” at any time to see what you can say. Say “go to sleep” to pause."
                : "Talkpoint lets someone use this phone by voice alone. Ask a helper to do these steps once.",
                17, GRAPHITE, false), 12);

        add(heading("Set up"), 36);
        step(1, "Allow the microphone", "So Talkpoint can hear commands.", mic, "Allow",
                v -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1));
        step(2, "Allow phone calls", "Optional. Lets “answer call” and “hang up” work.", calls, "Allow",
                v -> requestPermissions(new String[]{Manifest.permission.ANSWER_PHONE_CALLS,
                        Manifest.permission.READ_PHONE_STATE}, 2));
        step(3, "Allow restricted settings",
                "Android blocks this for apps installed from a file. In App info, tap ⋮ at the top, then Allow restricted settings. Skip this if step 4 works.",
                on, "Open App info",
                v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()))));
        step(4, "Turn on Talkpoint", "In Accessibility, open Talkpoint and switch it on.", on, "Open Accessibility",
                v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        step(5, "Turn on offline speech",
                "Optional, but faster and works without internet. In Settings, search “offline speech” or “speech recognition” and download your language.",
                false, "Open Settings",
                v -> openSpeechSettings());

        add(heading("Options"), 36);
        SharedPreferences prefs = getSharedPreferences(TalkService.PREFS, MODE_PRIVATE);
        Switch quiet = new Switch(this);
        quiet.setText("Silence the listening beep");
        quiet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        quiet.setTextColor(INK);
        quiet.setChecked(prefs.getBoolean(TalkService.PREF_QUIET, false));
        quiet.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(TalkService.PREF_QUIET, c).apply());
        add(quiet, 12);
        add(text("Some phones beep each time listening restarts. This mutes system sounds for a moment at each restart.",
                15, GRAPHITE, false), 4);

        add(heading("Things to say"), 36);
        group("Tap things",
                "tap Send", "open WhatsApp", "show numbers, then say a number",
                "show grid, then a number to zoom, then tap", "cancel");
        group("Move around",
                "scroll down, scroll up a lot", "swipe left", "go back, go home",
                "recent apps, notifications, quick settings");
        group("Write",
                "type see you at five", "delete last word, clear text", "send");
        group("Cursor",
                "show cursor", "up, down a bit, left a lot", "tap, long press, double tap");
        group("Phone",
                "answer call, hang up", "volume up, volume down", "lock phone, take screenshot");
        group("Listening",
                "help", "go to sleep", "wake up");

        setContentView(scroll);
    }

    // ------------------------------------------------------------------ pieces

    private boolean granted(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean serviceOn() {
        if (TalkService.running) return true;
        String list = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return list != null && list.contains(getPackageName() + "/");
    }

    private int px(float v) { return Math.round(v * dp); }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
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

    private TextView heading(String s) {
        TextView t = text(s, 22, INK, true);
        t.setPadding(0, 0, 0, px(4));
        return t;
    }

    private void add(View v, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(topDp);
        page.addView(v, lp);
    }

    /** One numbered setup step. The steps really are an order, so they carry numbers. */
    private void step(int n, String title, String body, boolean done, String button, View.OnClickListener go) {
        LinearLayout r = row();
        r.setPadding(0, px(16), 0, px(16));
        TextView num = text(String.valueOf(n), 17, done ? GRAPHITE : PAPER, true);
        num.setGravity(Gravity.CENTER);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        if (done) { dot.setColor(PAPER); dot.setStroke(px(1.5f), GRAPHITE); }
        else dot.setColor(INK);
        num.setBackground(dot);
        r.addView(num, new LinearLayout.LayoutParams(px(32), px(32)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(16), 0, 0, 0);
        col.addView(text(title, 18, INK, true));
        TextView bt = text(body, 15, GRAPHITE, false);
        bt.setPadding(0, px(2), 0, px(10));
        col.addView(bt);
        if (done) {
            col.addView(text("Done", 15, GRAPHITE, true));
        } else {
            TextView btn = text(button, 16, PAPER, true);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(px(20), 0, px(20), 0);
            btn.setMinHeight(px(48));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(INK);
            bg.setCornerRadius(px(24));
            btn.setBackground(bg);
            btn.setFocusable(true);
            btn.setClickable(true);
            btn.setOnClickListener(go);
            btn.setContentDescription(button + ": " + title);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, px(48));
            col.addView(btn, lp);
        }
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        View line = new View(this);
        line.setBackgroundColor(RULE);
        page.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1)));
        page.addView(r);
    }

    private void group(String title, String... lines) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(16), px(14), px(16), px(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(MIST);
        bg.setCornerRadius(px(12));
        box.setBackground(bg);
        box.addView(text(title, 15, GRAPHITE, true));
        for (String l : lines) {
            TextView t = text("“" + l + "”", 18, INK, false);
            t.setPadding(0, px(6), 0, 0);
            box.addView(t);
        }
        add(box, 12);
    }

    /** The overlay's listening ring, drawn large: filled-in when listening, faint when off. */
    private final class Ring extends View {
        private final boolean live;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Ring(boolean live) { super(MainActivity.this); this.live = live; }
        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(live ? INK : MIST);
            c.drawCircle(cx, cy, getWidth() / 2f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.5f * dp);
            p.setColor(live ? PAPER : Color.argb(110, 0, 0, 0));
            c.drawCircle(cx, cy, getWidth() * 0.22f, p);
            if (live) {
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy, getWidth() * 0.07f, p);
            }
        }
    }

    // Opens the phone's speech/language settings, trying the most specific screen first.
    private void openSpeechSettings() {
        String[] actions = {
                "android.settings.VOICE_INPUT_SETTINGS",
                Settings.ACTION_LOCALE_SETTINGS,
                Settings.ACTION_SETTINGS };
        for (String a : actions) {
            try {
                Intent i = new Intent(a);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (Exception ignored) { }
        }
        android.widget.Toast.makeText(this, "Open Settings and search for offline speech",
                android.widget.Toast.LENGTH_LONG).show();
    }
}
